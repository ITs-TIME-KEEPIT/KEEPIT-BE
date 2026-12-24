package com.keepit.notification.service;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.notification.exception.NotificationErrorCode;
import com.keepit.notification.repository.PushDeviceRepository;
import com.keepit.user.entity.RefreshToken;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PushDeviceService {

	private static final int MAX_TOKEN_LENGTH = 2048;

	private final UserRepository userRepository;
	private final RefreshTokenRepository refreshTokenRepository;
	private final PushDeviceRepository pushDeviceRepository;
	private final Clock clock;

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void register(Long userId, Long sessionId, String token) {
		// 원문에 손대지 않고 길이와 공백 없는 출력 가능 ASCII 범위를 확인한다.
		if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH
				|| token.chars().anyMatch(character -> character < '!' || character > '~')) {
			throw new BaseException(NotificationErrorCode.INVALID_PUSH_TOKEN);
		}

		// 로그인·로그아웃·탈퇴와 같은 회원 행을 잠가 등록 순서를 정한다.
		User user = userRepository.lockById(userId)
				.orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));

		// 필터를 통과한 뒤 세션이 종료되거나 교체됐으면 기기를 등록할 수 없다.
		refreshTokenRepository.findByUserId(userId)
				.map(RefreshToken::getId)
				.filter(currentSessionId -> currentSessionId.equals(sessionId))
				.orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));

		// 잠금을 기다리는 동안 바뀔 수 있는 회원 상태와 프로필을 다시 확인한다.
		if (user.getStatus() == UserStatus.DELETED) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (!user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.PROFILE_REQUIRED);
		}

		// 네이티브 쿼리는 JPA 감사를 거치지 않으므로 DB 정밀도에 맞춘 시각을 직접 넣는다.
		LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
		pushDeviceRepository.upsertRegistration(userId, token, now);

		// 같은 트랜잭션에서 이전 소유자의 작업을 지워 계정 전환 뒤 옛 작업이 발송되지 않게 한다.
		pushDeviceRepository.deleteOtherOwnersTasks(userId, token);
	}
}
