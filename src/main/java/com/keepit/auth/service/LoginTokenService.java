package com.keepit.auth.service;

import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.notification.repository.PushDeviceRepository;
import com.keepit.user.entity.RefreshToken;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoginTokenService {

	private final JwtTokenProvider jwt;
	private final RefreshTokenRepository refreshTokens;
	private final UserRepository users;
	private final PushDeviceRepository pushDeviceRepository;
	private final Clock clock;

	public record Tokens(String accessToken, String refreshToken) {}

	// 회원 잠금을 잡은 호출자와 같은 트랜잭션에서 토큰까지 저장한다.
	@Transactional(propagation = Propagation.MANDATORY)
	public Tokens issue(User user) {
		// 활성 회원의 프로필이 완료된 뒤에 일반 로그인 토큰을 발급한다.
		if (user.getStatus() != UserStatus.ACTIVE || !user.isProfileComplete()) {
			throw new IllegalStateException("활성 상태에서 프로필을 완성한 회원만 로그인할 수 있습니다.");
		}
		return issue(user, refreshTokens.findByUserId(user.getId()).orElse(null));
	}

	@Transactional
	public LoginResult refresh(String refreshToken) {
		// 요청 헤더에서 추출한 KEEPIT 리프레시 토큰의 서명과 용도를 확인한다.
		if (refreshToken == null) {
			throw new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN_INPUT);
		}
		long userId = jwt.readRefreshMemberId(refreshToken)
				.orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN));

		// 로그인·프로필 등록과 같은 회원 행을 잠가 기존 토큰 확인과 교체를 직렬화한다.
		User user = users.lockById(userId).orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN));
		RefreshToken session = refreshTokens.findByUserId(userId)
				.orElseThrow(() -> new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN));
		if (!session.getTokenHash().equals(hash(refreshToken)) || !session.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
			throw new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN);
		}

		// 정지 안내는 유효한 토큰을 가진 회원에게만 반환하고, 활성 프로필에만 새 토큰을 발급한다.
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		if (user.getStatus() != UserStatus.ACTIVE || !user.isProfileComplete()) {
			throw new BaseException(AuthErrorCode.INVALID_REFRESH_TOKEN);
		}
		return LoginResult.authenticated(userId, issue(user, session));
	}

	@Transactional
	public void logout(long userId, long sessionId) {
		// 로그인·재발급·프로필 등록과 같은 회원 행을 잠그고, 회원이 사라졌으면 401로 응답한다.
		users.lockById(userId).orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));

		// 인증된 세션만 삭제해 재로그인으로 만들어진 새 세션을 보호한다.
		if (refreshTokens.deleteSessionByUserIdAndId(userId, sessionId) == 0) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}

		// 세션 종료가 확인된 회원의 기기를 지워 로그아웃 뒤 발송 대상에서 제외한다.
		pushDeviceRepository.deleteAllByUserId(userId);
	}

	private Tokens issue(User user, RefreshToken session) {
		// 리프레시 토큰 원문은 클라이언트에만 전달하고 DB에는 해시를 남긴다.
		String refresh = jwt.createRefreshToken(user.getId());
		String hash = hash(refresh);
		var expiresAt = jwt.getExpiresAt(refresh);

		// 기존 세션의 해시와 만료 시각을 갱신해 유효한 액세스 토큰은 기존 만료 시각까지 사용할 수 있게 한다.
		if (session == null) {
			session = refreshTokens.save(RefreshToken.builder().user(user).tokenHash(hash).expiresAt(expiresAt).build());
		} else {
			session.rotate(hash, expiresAt);
		}
		String access = jwt.createAccessToken(user.getId(), user.getRole().name(), session.getId());
		return new Tokens(access, refresh);
	}

	private String hash(String token) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
		}
	}

}
