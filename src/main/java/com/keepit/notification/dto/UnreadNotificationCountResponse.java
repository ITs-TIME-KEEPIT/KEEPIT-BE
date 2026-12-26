package com.keepit.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 읽음 상태를 변경하지 않고 본인이 아직 읽지 않은 알림 수만 내려준다. */
public record UnreadNotificationCountResponse(
		@Schema(description = "본인이 읽지 않은 알림 개수.", example = "3")
		long unreadCount
) {
}
