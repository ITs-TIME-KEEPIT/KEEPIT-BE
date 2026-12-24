package com.keepit.notification.dto;

import com.keepit.notification.entity.NotificationType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 알림 문구는 클라이언트가 타입으로 만들고, 서버는 목록에 필요한 값만 내려준다. */
public record NotificationItemResponse(
		@Schema(description = "알림 ID. 목록의 정렬 및 커서 기준이다.", example = "42")
		Long notificationId,
		@Schema(description = """
				클라이언트에서 표시할 알림 문구의 기준이다.

				- `REQUEST_ARRIVED` 새 대여 신청 도착
				- `ACCEPTED` 대여 신청 수락
				- `REJECTED` 대여 신청 거절
				- `EXPIRED` 응답 기한이 지나 대여 신청 만료
				- `INVALIDATED` 대여 신청 무효 처리
				- `CANCELED` 대여 신청 또는 거래 취소
				- `REMINDER_START` 대여 시작 일정 안내
				- `REMINDER_RETURN` 반납 일정 안내
				- `ADMIN_STATUS_CHANGED` 관리자에 의한 상태 변경 안내
				""", example = "ACCEPTED")
		NotificationType type,
		@Schema(description = "연결된 대여 ID. 대여와 무관한 알림이면 null이다.", nullable = true, example = "101")
		Long rentalId,
		@Schema(description = "true면 읽음, false면 안 읽음이다.", example = "false")
		boolean read,
		@Schema(description = "알림 생성 시각(ISO 8601).", example = "2026-12-23T14:30:00")
		LocalDateTime createdAt
) {
}
