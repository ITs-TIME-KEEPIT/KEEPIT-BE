package com.keepit.user.service;

import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.global.security.AuthorizationHeaders;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import com.keepit.user.dto.UserProfileResponse;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.exception.UserErrorCode;
import com.keepit.user.repository.ProfileQueryRepository;
import com.keepit.user.repository.RentalActivitySummary;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

/** 회원 프로필 등록, 조회, 수정을 담당한다. */
@Service
@RequiredArgsConstructor
public class ProfileService {

	// 닉네임은 완성형 한글과 영문 대소문자, 숫자 0~9로 이루어진 2~10자만 허용한다.
	private static final Pattern NICKNAME = Pattern.compile("[가-힣A-Za-z0-9]{2,10}");
	private static final Pattern PHONE = Pattern.compile("[0-9]{1,20}");

	// 프로필 조회는 대여가 수락된 시점부터 반납 확인 전까지를 진행 중으로 집계한다.
	private static final Set<RentalStatus> IN_PROGRESS = Set.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);

	private final JwtTokenProvider jwtTokenProvider;
	private final UserRepository userRepository;
	private final LoginTokenService loginTokenService;
	private final ImageFileStorage imageFileStorage;
	// 애플리케이션이 사용하는 서버 시계로 동의 시각을 기록한다.
	private final Clock clock;
	private final ProfileQueryRepository profileQueryRepository;

	@Transactional(readOnly = true)
	public NicknameAvailabilityResponse checkNicknameAvailability(String nickname) {
		// 등록과 같은 규칙으로 닉네임을 정규화하고 잘못된 입력은 조회 전에 거절한다.
		String cleanNickname = normalizeNickname(nickname);

		// 탈퇴하면 닉네임이 즉시 해제되고 정지 회원의 닉네임은 계속 남는다.
		return new NicknameAvailabilityResponse(userRepository.nicknameExists(cleanNickname) == 0);
	}

	@Transactional
	public LoginResult register(String authorization, String nickname, String phone,
			Boolean termsAgreed, Boolean privacyAgreed, MultipartFile image) {
		// 요청자 ID는 입력값 대신 서버가 서명한 등록 토큰에서 얻는다. Bearer 접두사는 선택이며 대소문자를 구분하지 않는다.
		String signupToken = AuthorizationHeaders.extractToken(authorization);
		if (signupToken == null) {
			throw new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
		}
		// identity : long memberId, String registration
		var identity = jwtTokenProvider.readSignupIdentity(signupToken)
				.orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
		// 전화번호를 검사하기 전에 저장할 닉네임을 검증한다.
		String cleanNickname = normalizeNickname(nickname);
		validatePhone(phone);

		// 회원 행을 잠근 뒤 탈퇴 여부를 확인해 옛 계정의 프로필 등록을 막는다.
		User user = userRepository.lockById(identity.memberId()).orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
		if (user.getStatus() == UserStatus.DELETED) {
			throw new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
		}

		// 토큰 발급 후 정지되었거나 다른 요청이 이미 등록을 마쳤는지 확인한다.
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (user.getStatus() == UserStatus.ACTIVE && user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.PROFILE_COMPLETED);
		}

		// 토큰을 발급할 때와 가입 정보가 달라졌으면 새 등록 토큰을 요구한다.
		if (!user.registrationContext().equals(identity.registration())) {
			throw new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
		}

		// 등록 상태를 확인한 뒤 두 동의가 모두 true일 때만 사진 처리와 세션 발급으로 진행한다.
		if (!Boolean.TRUE.equals(termsAgreed) || !Boolean.TRUE.equals(privacyAgreed)) {
			throw new BaseException(AuthErrorCode.REQUIRED_AGREEMENT_MISSING);
		}

		// 사진은 선택이며, 프로필 갱신과 토큰 해시 저장을 함께 커밋한다.
		String key = hasSelectedImage(image) ? imageFileStorage.store(image, "profiles") : null;

		// 두 동의에 같은 서버 시각을 사용하고 프로필과 함께 저장한다.
		LocalDateTime agreedAt = LocalDateTime.now(clock);
		user.completeProfile(cleanNickname, phone, key);
		user.recordRequiredAgreements(agreedAt);
		flushProfileChanges();
		return LoginResult.authenticated(user.getId(), loginTokenService.issue(user));
	}

	@Transactional
	public MyProfileResponse updateMyProfile(Long userId, String nickname, String phone, MultipartFile profileImage) {
		// 제출한 값만 등록과 같은 규칙으로 검사해 저장된 값은 재검증하지 않는다.
		String cleanNickname = nickname == null ? null : normalizeNickname(nickname);
		if (phone != null) {
			validatePhone(phone);
		}
		boolean hasImage = hasSelectedImage(profileImage);

		// 수정할 필드가 없으면 회원을 잠그기 전에 거절한다.
		if (nickname == null && phone == null && !hasImage) {
			throw new BaseException(UserErrorCode.PROFILE_UPDATE_FIELD_REQUIRED);
		}

		// 같은 회원의 수정 요청을 직렬화하고 인증 이후 바뀐 계정 상태를 다시 확인한다.
		User user = userRepository.lockById(userId)
				.orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));
		if (user.getStatus() == UserStatus.DELETED) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (!user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.PROFILE_REQUIRED);
		}

		// 교체 전 키를 보관하고, 선택한 새 사진은 롤백 시 정리되도록 저장한다.
		String oldProfileImageKey = user.getProfileImageKey();
		String profileImageKey = hasImage ? imageFileStorage.store(profileImage, "profiles") : null;

		// 제출한 필드를 반영하고 닉네임 고유 제약 위반을 응답 전에 확인한다.
		user.updateProfile(cleanNickname, phone, profileImageKey);
		flushProfileChanges();

		// 사진 키가 실제로 바뀌면 커밋 후에만 옛 파일을 삭제한다.
		if (profileImageKey != null && StringUtils.hasText(oldProfileImageKey) && !profileImageKey.equals(oldProfileImageKey)) {
			imageFileStorage.deleteAfterCommit(oldProfileImageKey);
		}

		// 트랜잭션 안에서 지역과 활동 집계를 읽어 본인 조회와 같은 응답을 만든다.
		return toMyProfileResponse(user);
	}

	private void flushProfileChanges() {
		// 등록과 수정에서 닉네임 고유 제약 위반만 중복 오류로 변환한다.
		try {
			userRepository.flush();
		} catch (DataIntegrityViolationException exception) {
			if (exception.getCause() instanceof ConstraintViolationException violation) {
				String constraint = violation.getConstraintName();
				if ("uk_users_nickname".equals(constraint) || "users.uk_users_nickname".equals(constraint)) {
					throw new BaseException(AuthErrorCode.NICKNAME_TAKEN);
				}
			}
			throw exception;
		}
	}

	private static String normalizeNickname(String nickname) {
		// 닉네임이 누락되면 입력 오류로 처리한다.
		if (nickname == null) {
			throw new BaseException(AuthErrorCode.INVALID_NICKNAME);
		}

		// 양끝의 ASCII 공백만 건너뛰어 탭과 다른 공백 문자도 검증 대상에 남긴다.
		int start = 0;
		int end = nickname.length();
		while (start < end && nickname.charAt(start) == ' ') {
			start++;
		}
		while (start < end && nickname.charAt(end - 1) == ' ') {
			end--;
		}

		// 공백을 뺀 닉네임 전체가 문자와 길이 조건을 만족해야 저장한다.
		String cleanNickname = nickname.substring(start, end);
		if (!NICKNAME.matcher(cleanNickname).matches()) {
			throw new BaseException(AuthErrorCode.INVALID_NICKNAME);
		}
		return cleanNickname;
	}

	private static void validatePhone(String phone) {
		// 입력 원문이 ASCII 숫자 1~20자리인지 확인한다.
		if (phone == null || !PHONE.matcher(phone).matches()) {
			throw new BaseException(AuthErrorCode.INVALID_PHONE);
		}
	}

	private static boolean hasSelectedImage(MultipartFile image) {
		// 파일명과 내용이 모두 빈 파트는 파일을 선택하지 않은 것으로 본다.
		return image != null && (!image.isEmpty() || StringUtils.hasLength(image.getOriginalFilename()));
	}

	@Transactional(readOnly = true)
	public MyProfileResponse getMyProfile(Long userId) {
		// 회원 조회가 허용된 뒤에만 옷과 거래를 집계한다.
		return toMyProfileResponse(findVisibleUser(userId));
	}

	private MyProfileResponse toMyProfileResponse(User user) {
		// 조회와 수정에서 같은 활동 집계와 저장된 전화번호를 반환한다.
		ActivitySummary activity = countActivity(user.getId());
		return new MyProfileResponse(user.getId(), user.getNickname(), profileImageUrl(user),
				RegionResponse.from(user.getRegion()), user.getPhone(), activity.clothesCount(),
				activity.inProgressRentalCount(), activity.completedRentalCount());
	}

	@Transactional(readOnly = true)
	public UserProfileResponse getUserProfile(Long userId) {
		// 조회 가능 여부를 확인한 뒤 경로로 지정한 회원의 활동을 집계한다.
		User user = findVisibleUser(userId);
		ActivitySummary activity = countActivity(user.getId());

		// 공개 프로필의 가입 시각에는 이미 조회한 회원의 생성 시각을 담는다.
		return new UserProfileResponse(user.getId(), user.getNickname(), profileImageUrl(user),
				RegionResponse.from(user.getRegion()), user.getCreatedAt(), activity.clothesCount(),
				activity.inProgressRentalCount(), activity.completedRentalCount());
	}

	private ActivitySummary countActivity(Long userId) {
		// 두 프로필에 같은 기준을 적용해 조회 대상 회원의 옷과 대여 거래를 센다.
		long clothesCount = profileQueryRepository.countClothes(userId);
		RentalActivitySummary rentalActivity = profileQueryRepository.countRentalActivity(userId, IN_PROGRESS, RentalStatus.COMPLETED);
		return new ActivitySummary(clothesCount, rentalActivity.inProgressCount(), rentalActivity.completedCount());
	}

	private record ActivitySummary(long clothesCount, long inProgressRentalCount, long completedRentalCount) {}

	private User findVisibleUser(Long userId) {
		// 활성 상태와 기존 프로필 완료 기준을 적용하고 조회할 수 없는 이유는 같은 오류로 응답한다.
		return profileQueryRepository.findUserWithRegion(userId)
				.filter(user -> user.getStatus() == UserStatus.ACTIVE && user.isProfileComplete())
				.orElseThrow(() -> new BaseException(UserErrorCode.USER_NOT_FOUND));
	}

	private String profileImageUrl(User user) {
		// 저장된 사진 키가 있을 때만 응답에 사용할 URL을 만든다.
		String key = user.getProfileImageKey();
		return StringUtils.hasText(key) ? imageFileStorage.getUrl(key) : null;
	}

}
