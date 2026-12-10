package com.keepit.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.keepit.auth.service.LoginTokenService;
import io.swagger.v3.oas.annotations.media.Schema;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LoginResult(
		// 정해진 값만 오는 필드라 Swagger 설명에 값별 의미와 함께 오는 토큰을 적어 둔다.
		@Schema(description = """
				로그인 결과 상태. 다음 두 값 중 하나만 온다.
				- `PROFILE_REQUIRED`: 프로필 등록이 필요한 회원. `signupToken`만 발급되고 `userId`·`accessToken`·`refreshToken`은 오지 않는다.
				- `AUTHENTICATED`: 프로필이 완료된 회원. `userId`·`accessToken`·`refreshToken`이 발급되고 `signupToken`은 오지 않는다.
				""")
		Status status,
		Long userId,
		String accessToken,
		String refreshToken,
		String signupToken) {

	public enum Status { PROFILE_REQUIRED, AUTHENTICATED }

	public static LoginResult profileRequired(String signupToken) {
		return new LoginResult(Status.PROFILE_REQUIRED, null, null, null, signupToken);
	}

	public static LoginResult authenticated(Long userId, LoginTokenService.Tokens tokens) {
		return new LoginResult(Status.AUTHENTICATED, userId, tokens.accessToken(), tokens.refreshToken(), null);
	}

}
