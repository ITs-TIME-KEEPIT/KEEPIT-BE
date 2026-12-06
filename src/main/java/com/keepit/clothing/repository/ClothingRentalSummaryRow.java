package com.keepit.clothing.repository;

import java.time.LocalDateTime;

/**
 * 옷 하나의 대여 집계(ClothingRepository.summarizeRentals 결과).
 *
 * @param acceptableRequestCount  수락 가능한 신청 수
 * @param earliestRequestExpiresAt 수락 가능한 신청 중 가장 이른 응답 마감 시각, 없으면 null
 * @param lastCompletedAt          완료된 거래 중 가장 최근 완료 시각, 없으면 null
 */
public record ClothingRentalSummaryRow(
		Long clothingId,
		Long acceptableRequestCount,
		LocalDateTime earliestRequestExpiresAt,
		LocalDateTime lastCompletedAt
) {
}
