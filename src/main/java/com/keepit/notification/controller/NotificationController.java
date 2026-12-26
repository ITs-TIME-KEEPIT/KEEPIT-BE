package com.keepit.notification.controller;

import com.keepit.global.response.SuccessResponse;
import com.keepit.notification.controller.docs.NotificationApiDocs;
import com.keepit.notification.dto.NotificationListResponse;
import com.keepit.notification.dto.UnreadNotificationCountResponse;
import com.keepit.notification.service.NotificationQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me/notifications")
@RequiredArgsConstructor
public class NotificationController implements NotificationApiDocs.Inbox {

	private final NotificationQueryService notificationQueryService;

	@Override
	@GetMapping
	public SuccessResponse<NotificationListResponse> getMyNotifications(@AuthenticationPrincipal Long userId,
			@RequestParam(required = false) Long cursor,
			@RequestParam(defaultValue = "20") int size) {
		// 요청한 페이지 크기와 커서를 적용해 로그인한 회원의 알림만 반환한다.
		return SuccessResponse.ok(notificationQueryService.getMyNotifications(userId, cursor, size));
	}

	@Override
	@GetMapping("/unread")
	public SuccessResponse<UnreadNotificationCountResponse> getUnreadCount(@AuthenticationPrincipal Long userId) {
		// 본인의 안 읽은 알림 개수를 반환한다.
		return SuccessResponse.ok(notificationQueryService.getUnreadCount(userId));
	}

	@Override
	@PatchMapping("/{notificationId}/read")
	public SuccessResponse<Void> markAsRead(@AuthenticationPrincipal Long userId,
			@PathVariable Long notificationId) {
		// 소유권이 확인된 알림의 읽음 처리 결과를 빈 성공 응답으로 반환한다.
		notificationQueryService.markAsRead(userId, notificationId);
		return SuccessResponse.ok();
	}
}
