package com.keepit.rental.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * 거래 취소 요청 (PATCH /api/v1/rentals/{rentalId}/cancel).
 *
 * @param reason 취소 사유. 수락 후 취소일 때만 필수이고, 수락 전 취소는 본문 없이 보내도 된다
 */
public record RentalCancelRequest(
		@Schema(description = "취소 사유. 수락 후 취소(ACCEPTED 상태)일 때만 필수, 255자까지",
				example = "일정이 바뀌어 약속을 지킬 수 없게 됐어요")
		@Size(max = 255, message = "취소 사유는 255자까지 입력할 수 있습니다.") String reason
) {
}
