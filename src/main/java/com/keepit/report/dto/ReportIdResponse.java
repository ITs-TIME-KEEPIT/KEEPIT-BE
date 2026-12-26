package com.keepit.report.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 새로 접수된 신고의 id.
 */
public record ReportIdResponse(
		@Schema(description = "새로 접수된 신고 id", example = "7") Long reportId) {
}
