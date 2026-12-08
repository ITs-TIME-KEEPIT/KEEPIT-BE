package com.keepit.clothing.dto;

/**
 * 홈 목록 필터·검색 결과 개수 (필터 시트 "N개 옷 보기", 검색 결과 개수). 목록과 같은 조건으로 센다.
 */
public record ClothingCountResponse(
		long count
) {
}
