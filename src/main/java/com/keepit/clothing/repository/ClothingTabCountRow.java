package com.keepit.clothing.repository;

/**
 * 프로필 올린 옷 목록의 탭별 옷 개수(ClothingRepository.countOwnedTabs 결과).
 * 옷이 하나도 없으면 두 값 모두 null이다(sum의 결과).
 */
public record ClothingTabCountRow(
		Long availableCount,
		Long unavailableCount
) {
}
