package com.keepit.auth.controller;

import com.keepit.auth.controller.docs.AuthApiDocs;
import com.keepit.global.response.SuccessResponse;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.service.UserDeleteService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.annotation.CurrentSecurityContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 인증된 회원 본인의 탈퇴 요청을 처리한다. */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class UserDeleteController implements AuthApiDocs.UserDelete {

	private final UserDeleteService userDeleteService;

	@Override
	@PostMapping("/delete")
	public ResponseEntity<SuccessResponse<Void>> deleteUser(@AuthenticationPrincipal Long userId,
			@CurrentSecurityContext(expression = "authentication.details") Long sessionId,
			@RequestBody UserDeleteRequest userDeleteRequest) {
		// 인증 당시의 세션으로만 탈퇴하도록 회원 ID와 세션 ID를 함께 전달한다.
		// 요청 본문의 탈퇴 사유와 기타 의견을 함께 전달한다.
		userDeleteService.deleteUser(userId, sessionId, userDeleteRequest);

		// 탈퇴가 커밋된 뒤에만 캐시할 수 없는 빈 성공 응답을 보낸다.
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok());
	}
}
