package com.keepit.auth.controller;

import com.keepit.auth.controller.docs.AuthApiDocs;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.response.SuccessResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.annotation.CurrentSecurityContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class LogoutController implements AuthApiDocs.Logout {

	private final LoginTokenService loginTokenService;

	@Override
	@PostMapping("/logout")
	public ResponseEntity<SuccessResponse<Void>> logout(@AuthenticationPrincipal Long userId,
			@CurrentSecurityContext(expression = "authentication.details") Long sessionId) {
		// 필터에서 확인한 세션을 종료해 그 세션을 공유하는 기기를 모두 로그아웃한다.
		loginTokenService.logout(userId, sessionId);

		// 로그아웃 결과를 캐시하지 않도록 빈 성공 응답을 보낸다.
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok());
	}
}
