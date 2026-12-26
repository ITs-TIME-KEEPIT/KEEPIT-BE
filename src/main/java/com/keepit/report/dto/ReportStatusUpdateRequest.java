package com.keepit.report.dto;

import com.keepit.report.entity.ReportStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 운영자가 신고 처리 상태를 옮기는 요청 (PATCH /api/v1/admin/reports/{reportId}).
 *
 * @param adminNote 처리 메모. 선택이고, 보내지 않으면 앞서 적어 둔 메모를 그대로 둔다
 */
public record ReportStatusUpdateRequest(
		@Schema(description = "옮길 상태. REVIEWING=검토 중, RESOLVED=종결. "
				+ "접수→검토 중→종결 한 방향으로만 갈 수 있고, 종결된 신고는 더 바꿀 수 없다",
				example = "RESOLVED", requiredMode = Schema.RequiredMode.REQUIRED,
				allowableValues = {"REVIEWING", "RESOLVED"})
		@NotNull(message = "옮길 상태를 선택해 주세요.") ReportStatus status,

		@Schema(description = "운영자 처리 메모. 선택이고 1000자까지. 보내지 않으면 기존 메모를 그대로 둔다",
				example = "양쪽 확인 후 세탁비 정산 안내함")
		@Size(max = 1000, message = "처리 메모는 1000자까지 입력할 수 있습니다.") String adminNote
) {
}
