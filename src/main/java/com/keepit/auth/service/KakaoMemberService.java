package com.keepit.auth.service;

import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.exception.BaseException;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class KakaoMemberService {

	private final UserRepository users;
	private final JwtTokenProvider jwt;
	private final LoginTokenService loginTokens;

	@Transactional
	public LoginResult login(String kakaoId) {
		// 탈퇴 시 카카오 ID가 지워지므로 재가입도 첫 로그인처럼 새 회원 행을 만들고 잠근다.
		users.ensureUserAndLock(kakaoId);
		User user = users.findByKakaoId(kakaoId).orElseThrow();

		// 정지 회원에게는 등록 토큰과 로그인 토큰을 모두 발급하지 않는다.
		if (user.getStatus() == UserStatus.SUSPENDED) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}

		// 프로필을 완성하기 전에는 등록 토큰만 발급한다.
		if (!user.isProfileComplete()) {
			return LoginResult.profileRequired(jwt.createSignupToken(user.getId(), user.registrationContext()));
		}

		// 완성된 프로필만 일반 로그인으로 처리한다.
		return LoginResult.authenticated(user.getId(), loginTokens.issue(user));
	}

}
