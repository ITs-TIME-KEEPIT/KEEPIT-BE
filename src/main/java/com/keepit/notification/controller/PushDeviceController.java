package com.keepit.notification.controller;

import com.keepit.global.response.SuccessResponse;
import com.keepit.notification.controller.docs.NotificationApiDocs;
import com.keepit.notification.dto.PushDeviceRegisterRequest;
import com.keepit.notification.service.PushDeviceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.annotation.CurrentSecurityContext;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me/tokens")
@RequiredArgsConstructor
public class PushDeviceController implements NotificationApiDocs.PushDeviceRegistration {

	private final PushDeviceService pushDeviceService;

	@Override
	@PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	public SuccessResponse<Void> register(@AuthenticationPrincipal Long userId,
			@CurrentSecurityContext(expression = "authentication.details") Long sessionId,
			@RequestBody PushDeviceRegisterRequest request) {
		// JWT 필터가 확인한 회원과 세션으로 요청 토큰을 등록한다.
		pushDeviceService.register(userId, sessionId, request.token());

		// 등록 성공 시 토큰과 기기 정보는 응답에 포함하지 않는다.
		return SuccessResponse.ok();
	}
}
