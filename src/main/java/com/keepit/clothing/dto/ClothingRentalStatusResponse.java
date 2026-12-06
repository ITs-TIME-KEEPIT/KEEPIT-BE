package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingStatus;

/** 대여 중지·재개 결과. 변경 후(이미 같은 상태였으면 그대로인) 현재 상태를 준다. */
public record ClothingRentalStatusResponse(
		Long clothesId,
		ClothingStatus status
) {
}
