package com.keepit.report.dto;

import com.keepit.report.entity.ReportType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 거래 문제 신고 요청 (POST /api/v1/rentals/{rentalId}/reports).
 *
 * @param content 상세 내용. 선택이지만 type이 ETC일 때는 필수
 */
public record ReportCreateRequest(
		@Schema(description = "신고 유형(하나만 선택). DAMAGE_WASHABLE=얼룩·오염(세탁으로 지워질 것 같아요), "
				+ "DAMAGE_REPAIRABLE=수선이 필요해요(작은 구멍, 안 지워지는 얼룩), "
				+ "DAMAGE_UNWEARABLE=입을 수 없어요(찢어짐, 탈색), DELAY=반납이 늦어지고 있어요, "
				+ "NO_SHOW=옷을 받지 못했어요(노쇼), ETC=기타",
				example = "DAMAGE_UNWEARABLE", requiredMode = Schema.RequiredMode.REQUIRED)
		@NotNull(message = "신고 유형을 선택해 주세요.") ReportType type,

		@Schema(description = "어디에 어떤 문제가 있는지 적은 상세 내용. 선택이지만 type이 ETC면 필수, 1000자까지. "
				+ "공백만 보내면 입력하지 않은 것으로 본다",
				example = "소매 안쪽이 찢어져 있어요")
		@Size(max = 1000, message = "상세 내용은 1000자까지 입력할 수 있습니다.") String content
) {
}
