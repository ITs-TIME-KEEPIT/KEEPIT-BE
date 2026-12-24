package com.keepit.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 알림 ID 내림차순으로 읽은 목록 한 페이지다. */
public record NotificationListResponse(
		@Schema(description = "본인 알림 목록. 조회 결과가 없으면 빈 배열이다.")
		List<NotificationItemResponse> content,
		@Schema(description = "다음 페이지의 cursor에 넣을 마지막 알림 ID. 마지막 페이지면 null이다.", nullable = true)
		Long nextCursor,
		@Schema(description = "true면 다음 페이지가 있고, false면 마지막 페이지다.")
		boolean hasNext
) {
}
