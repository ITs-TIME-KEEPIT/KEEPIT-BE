package com.keepit.clothing.repository;

import java.time.LocalDate;

/**
 * 옷 하나의 대여 기간 한 건(ClothingRepository.findRentalPeriods 결과).
 */
public record ClothingRentalPeriodRow(
		Long clothingId,
		LocalDate startDate,
		LocalDate endDate
) {
}
