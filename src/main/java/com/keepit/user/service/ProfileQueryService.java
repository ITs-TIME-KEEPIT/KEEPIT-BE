package com.keepit.user.service;

import com.keepit.clothing.dto.RegionResponse;
import com.keepit.global.exception.BaseException;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.UserProfileResponse;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.exception.UserErrorCode;
import com.keepit.user.repository.ProfileQueryRepository;
import com.keepit.user.repository.RentalActivityRow;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProfileQueryService {

	// 마이페이지는 대여가 수락된 시점부터 반납 확인 전까지를 진행 중으로 집계한다.
	private static final Set<RentalStatus> IN_PROGRESS = Set.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);

	private final ProfileQueryRepository profileQueryRepository;
	private final ImageFileStorage imageFileStorage;

	public MyProfileResponse getMyProfile(Long userId) {
		// 회원 조회가 허용된 뒤에만 옷과 거래를 집계한다.
		User user = findVisibleUser(userId);
		long clothesCount = profileQueryRepository.countClothes(userId);
		RentalActivityRow rentalActivity = profileQueryRepository.countRentalActivity(userId, IN_PROGRESS,
				RentalStatus.COMPLETED);

		// 본인 응답에는 저장된 전화번호를 그대로 담는다.
		return new MyProfileResponse(user.getId(), user.getNickname(), profileImageUrl(user),
				RegionResponse.from(user.getRegion()), user.getPhone(), clothesCount,
				rentalActivity.inProgressCount(), rentalActivity.completedCount());
	}

	public UserProfileResponse getUserProfile(Long userId) {
		// 조회 가능한 회원과 지역을 한 번에 읽어 공개 필드만 응답에 담는다.
		User user = findVisibleUser(userId);
		return new UserProfileResponse(user.getId(), user.getNickname(), profileImageUrl(user),
				RegionResponse.from(user.getRegion()));
	}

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
