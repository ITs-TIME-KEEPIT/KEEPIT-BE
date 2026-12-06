package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingStatus;
import jakarta.validation.constraints.NotNull;

/**
 * 대여 중지·재개 요청. AVAILABLE(대여 가능) 또는 PAUSED(대여 중지).
 * 목록에 없는 값은 JSON 변환 단계에서 GLOBAL_400_2로 거절된다.
 * 숫자는 enum 순서로 읽힘(공용 설정으로 일괄 처리 검토 중).
 */
public record ClothingRentalStatusRequest(
		@NotNull(message = "대여 상태를 선택해 주세요.")
		ClothingStatus status
) {
}
