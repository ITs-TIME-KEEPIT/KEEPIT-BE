package com.keepit.auth.controller;

import com.keepit.auth.controller.docs.AuthApiDocs;
import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.service.KakaoLoginService;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.security.AuthorizationHeaders;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class KakaoLoginController implements AuthApiDocs.KakaoLogin {

	private final KakaoLoginService loginService;

	@Override
	@PostMapping("/api/v1/auth/kakao/login")
	public ResponseEntity<SuccessResponse<LoginResult>> login(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
		// 헤더에서 추출한 카카오 토큰을 기존 로그인 서비스에서 검증한다. 누락·형식 오류는 null로 넘겨 공통 입력 오류로 처리한다.
		var result = loginService.login(AuthorizationHeaders.extractToken(authorization));
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok(result));
	}
}
