package com.keepit.user.service;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.service.UserClothingCleanupService;
import com.keepit.global.exception.BaseException;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.service.FileDeletionService;
import com.keepit.notification.repository.PushDeviceRepository;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.service.UserRentalCleanupService;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserDeleteReason;
import com.keepit.user.entity.UserDeleteReasonRecord;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.exception.UserErrorCode;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserDeleteReasonRecordRepository;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

@Service
@RequiredArgsConstructor
public class UserDeleteService {

	private final PlatformTransactionManager transactionManager;
	private final ClothingRepository clothingRepository;
	private final RentalRepository rentalRepository;
	private final UserRepository userRepository;
	private final UserRentalCleanupService userRentalCleanupService;
	private final UserClothingCleanupService userClothingCleanupService;
	private final UserDeleteReasonRecordRepository userDeleteReasonRecordRepository;
	private final FileDeletionService fileDeletionService;
	private final RefreshTokenRepository refreshTokenRepository;
	private final PushDeviceRepository pushDeviceRepository;
	private final KakaoOAuthClient kakaoOAuthClient;
	private final Clock clock;

	public void deleteUser(Long userId, Long sessionId, UserDeleteRequest userDeleteRequest) {
		// 탈퇴 사유와 기타 의견의 입력 오류는 옷과 회원을 잠그기 전에 거절한다.
		UserDeleteReason reason = UserDeleteReason.fromCode(userDeleteRequest.reasonCode());

		String detail;
		if (reason == UserDeleteReason.ETC) {
			detail = reason.normalizeDetail(userDeleteRequest.reasonDetail());
		} else {
			detail = null;
		}

		// 잠금을 기다리는 동안 커밋된 옷 등록과 대여 신청을 두 번째 조회에서 볼 수 있어야 한다.
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

		// 잠글 옷 목록이 바뀌면 잠금을 모두 풀고 처음부터 한 번 더 시도한다.
		for (int attempt = 0; attempt < 2; attempt++) {
			Boolean deleted = transaction.execute(status -> {
				// 본인이 등록한 옷과 대여 신청한 옷을 ID 순으로 잠근다.
				List<Long> ids = clothingIdsToLock(userId);
				List<Long> locked = ids.isEmpty() ? List.of() : clothingRepository.lockIdsInOrder(ids);

				// 회원 행을 잠근 상태에서 요청을 인증한 세션을 종료한다.
				User user = lockMemberAndEndSession(userId, sessionId);

				// 옷 잠금 대기 중 새 옷이나 대여 신청이 커밋될 수 있으므로 잠금 대상이 바뀌면
				// 회원 잠금을 유지한 채 새 옷을 추가로 잠그지 않고 이 시도를 롤백한 뒤 처음부터 재시도한다.
				if (!ids.equals(clothingIdsToLock(userId)) || !ids.equals(locked)) {
					status.setRollbackOnly();
					return false;
				}

				// 거래·신고 검증이나 연결 해제에 실패하면 탈퇴 트랜잭션 전체를 다시 실행하지 않는다.
				deleteLockedUser(user, reason, detail);
				return true;
			});
			// 잠금 대상이 일치해 탈퇴를 커밋했으면 재시도 없이 끝낸다.
			if (Boolean.TRUE.equals(deleted)) {
				return;
			}
		}
		// 두 번째에도 잠금 대상이 달라지면 일부만 정리하지 않고 요청을 중단한다.
		throw new BaseException(ErrorResponseCode.SERVER_ERROR);
	}

	private List<Long> clothingIdsToLock(Long userId) {
		// 이미 숨긴 옷을 포함한 내 옷과 대기 중인 내 신청의 옷을 ID 순으로 중복 없이 모은다.
		TreeSet<Long> ids = new TreeSet<>(clothingRepository.findAllIdsByOwnerId(userId));
		ids.addAll(rentalRepository.findRequestedClothingIdsByBorrowerId(userId));
		return List.copyOf(ids);
	}

	private User lockMemberAndEndSession(Long userId, Long sessionId) {
		// 대기 신청 종료 알림이 FK로 상대 회원 행을 참조하므로 탈퇴자와 상대 회원을 ID 순으로 함께 잠가
		// 같은 회원들을 ID 순으로 잠그는 대여 신청·수락과 순환 대기가 생기지 않게 한다.
		// 옷 행을 먼저 잠갔으므로 이 상대 회원 목록은 잠금 뒤에 바뀌지 않는다.
		TreeSet<Long> userIdsToLock = new TreeSet<>(rentalRepository.findPendingCounterpartIds(userId));
		userIdsToLock.add(userId);
		userRepository.lockIdsInOrder(userIdsToLock);

		// 로그아웃·재로그인과 같은 회원 행을 잠가 세션 교체와 탈퇴를 직렬화한다.
		User user = userRepository.lockById(userId)
				.orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));

		// 이전 세션에는 거래·신고 상태를 알리지 않는다. 재시도나 탈퇴 실패 시 세션 삭제도 롤백된다.
		if (refreshTokenRepository.deleteSessionByUserIdAndId(userId, sessionId) != 1) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}

		// 잠금을 기다리는 사이 탈퇴가 끝났다면 기존 인증을 인정하지 않는다.
		if (user.getStatus() == UserStatus.DELETED) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}
		// 인증 후 정지됐거나 프로필 등록을 마치지 않은 회원에게는 사유별로 오류를 반환한다.
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (!user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.PROFILE_REQUIRED);
		}
		return user;
	}

	private void deleteLockedUser(User user, UserDeleteReason reason, String detail) {
		// 진행 중인 거래나 처리 중인 신고가 있으면 신청 종료와 개인정보 삭제 전에 중단한다.
		Long userId = user.getId();
		userRentalCleanupService.validateUserDeletion(userId);

		// 비식별 처리로 사라질 값은 잠근 회원에서 미리 읽는다.
		String kakaoId = user.getKakaoId();
		String profileImageKey = user.getProfileImageKey();
		LocalDateTime now = LocalDateTime.now(clock);

		// 신청을 먼저 종료해 거래 이력을 남긴 뒤 옷을 정리한다.
		userRentalCleanupService.closePendingRequests(userId, now);
		// 거래 이력이 없는 옷과 쓰이지 않는 이미지를 정리하고 삭제할 파일 키를 모은다.
		List<String> keys = new ArrayList<>(userClothingCleanupService.cleanUp(userId));
		// 카카오 연결 해제에 실패하면 기기와 발송 작업도 복원되도록 같은 트랜잭션에서 지운다.
		pushDeviceRepository.deleteAllByUserId(userId);
		// 상대 회원의 알림은 보존하고 탈퇴 회원이 받은 알림만 삭제한다.
		userRepository.deleteReceivedNotifications(userId);

		// 사유를 선택한 경우에만 회원과 연결되지 않는 날짜 단위의 기록을 남긴다.
		if (reason != null) {
			userDeleteReasonRecordRepository.save(new UserDeleteReasonRecord(reason.name(), detail, now.toLocalDate()));
		}

		// 옷과 이미지 정리에서 모은 키에 별도로 보관한 프로필 사진 키를 더한다.
		if (profileImageKey != null) {
			keys.add(profileImageKey);
		}
		// 파일 삭제 작업은 지금 저장하되 실제 삭제는 탈퇴가 커밋된 뒤에만 실행한다.
		fileDeletionService.register(keys);

		// 활성 회원 한 명만 비식별 처리됐는지 확인해 예상과 다르면 롤백한다.
		if (userRepository.anonymizeForDeletion(userId, now) != 1) {
			throw new BaseException(ErrorResponseCode.SERVER_ERROR);
		}
		// 카카오 연결을 끊기 전에 DB 쓰기 오류를 먼저 확인한다.
		userRepository.flush();
		// 연결 해제에 실패하면 앞선 변경도 되돌릴 수 있도록 커밋 전에 호출한다.
		unlinkKakao(kakaoId);
	}

	private void unlinkKakao(String kakaoId) {
		// 양의 회원번호만 전송하고, 변환 실패 시 원본 값이 예외 로그에 남지 않게 한다.
		long id;
		try {
			id = Long.parseLong(kakaoId);
		} catch (NumberFormatException exception) {
			throw new BaseException(UserErrorCode.KAKAO_UNLINK_FAILED);
		}
		if (id <= 0) {
			throw new BaseException(UserErrorCode.KAKAO_UNLINK_FAILED);
		}

		// 응답 유실 후 다시 요청해 이미 연결이 끊긴 경우도 성공으로 처리한다.
		try {
			KakaoUnlinkResult result = kakaoOAuthClient.unlink(id);
			if (result != KakaoUnlinkResult.UNLINKED && result != KakaoUnlinkResult.ALREADY_UNLINKED) {
				throw new BaseException(UserErrorCode.KAKAO_UNLINK_FAILED);
			}
		} catch (RestClientException exception) {
			// 카카오 예외에 포함될 수 있는 응답 본문과 인증 정보는 전달하지 않는다.
			throw new BaseException(UserErrorCode.KAKAO_UNLINK_FAILED);
		}
	}
}
