package com.keepit.user.service;

import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.exception.BaseException;
import com.keepit.global.security.AuthorizationHeaders;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class ProfileRegistrationService {

	// 닉네임은 완성형 한글과 영문 대소문자, 숫자 0~9로 이루어진 2~10자만 허용한다.
	private static final Pattern NICKNAME = Pattern.compile("[가-힣A-Za-z0-9]{2,10}");
	private static final Pattern PHONE = Pattern.compile("[0-9]{1,20}");

	private final JwtTokenProvider jwt;
	private final UserRepository users;
	private final LoginTokenService tokens;
	private final ImageFileStorage storage;
	// 애플리케이션이 사용하는 서버 시계로 동의 시각을 기록한다.
	private final Clock clock;

	@Transactional(readOnly = true)
	public NicknameAvailabilityResponse checkNicknameAvailability(String nickname) {
		// 등록과 같은 규칙으로 닉네임을 정규화하고 잘못된 입력은 조회 전에 거절한다.
		String cleanNickname = normalizeNickname(nickname);

		// 탈퇴·정지 회원의 닉네임도 계속 점유되므로 모든 회원을 대상으로 조회한다.
		return new NicknameAvailabilityResponse(users.nicknameExists(cleanNickname) == 0);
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
		var identity = jwt.readSignupIdentity(signupToken)
				.orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
		// 전화번호를 검사하기 전에 저장할 닉네임을 검증한다.
		String cleanNickname = normalizeNickname(nickname);
		if (phone == null || !PHONE.matcher(phone).matches()) {
			throw new BaseException(AuthErrorCode.INVALID_PHONE);
		}

		// 동시에 제출한 요청이나 발급 이후 정지·탈퇴된 계정을 다시 검사한다.
		User user = users.lockById(identity.memberId()).orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN));
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (user.getStatus() == UserStatus.ACTIVE && user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.PROFILE_COMPLETED);
		}
		if (!user.registrationContext().equals(identity.registration())) {
			throw new BaseException(AuthErrorCode.INVALID_SIGNUP_TOKEN);
		}

		// 등록 상태를 확인한 뒤 두 동의가 모두 true일 때만 사진 처리와 세션 발급으로 진행한다.
		if (!Boolean.TRUE.equals(termsAgreed) || !Boolean.TRUE.equals(privacyAgreed)) {
			throw new BaseException(AuthErrorCode.REQUIRED_AGREEMENT_MISSING);
		}

		// 사진은 선택이며, 프로필 갱신과 토큰 해시 저장을 함께 커밋한다.
		boolean hasImage = image != null && (!image.isEmpty() || StringUtils.hasLength(image.getOriginalFilename()));
		String key = hasImage ? storage.store(image, "profiles") : null;
		if (user.getStatus() == UserStatus.DELETED) {
			// 재가입 전 기기에서 보관한 토큰은 이전 로그인 행을 가리키도록 한다.
			tokens.endPreviousSession(user.getId());
		}
		// 두 동의에 같은 서버 시각을 사용하고 프로필과 함께 저장한다.
		LocalDateTime agreedAt = LocalDateTime.now(clock);
		user.completeProfile(cleanNickname, phone, key);
		user.recordRequiredAgreements(agreedAt);
		try {
			users.flush();
		} catch (DataIntegrityViolationException exception) {
			if (exception.getCause() instanceof ConstraintViolationException violation) {
				String constraint = violation.getConstraintName();
				if ("uk_users_nickname".equals(constraint) || "users.uk_users_nickname".equals(constraint)) {
					throw new BaseException(AuthErrorCode.NICKNAME_TAKEN);
				}
			}
			throw exception;
		}
		return LoginResult.authenticated(user.getId(), tokens.issue(user));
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

}
