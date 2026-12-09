package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import java.util.List;
import java.util.Objects;

/**
 * 홈 옷 목록·결과 개수의 필터·검색 조건 (BRW-202·203·204). 목록과 개수가 같은 조건을 쓴다.
 * 모든 값은 선택이고, 없으면 그 조건을 걸지 않는다. 같은 필터 안은 OR, 필터끼리는 AND.
 * <ul>
 *   <li>sizes: 정확 일치. 값이 있으면 잡화(ACC, FREE로 저장)는 빠진다</li>
 *   <li>colors: 선택한 색 중 하나라도 있으면 포함</li>
 *   <li>minFee·maxFee: 대여료 기준, 양쪽 포함</li>
 *   <li>keyword: 제목 포함 검색. 앞뒤 공백을 빼고 비면 조건 없음, 30자까지</li>
 * </ul>
 * 형식·범위 오류(minFee > maxFee, 검색어 30자 초과)는 공통 파라미터 오류 GLOBAL_400_3으로 끝난다.
 */
public record ClothingSearchCondition(
		ClothingCategory category,
		Integer regionId,
		List<ClothingSize> sizes,
		List<Color> colors,
		Integer minFee,
		Integer maxFee,
		String keyword
) {

	public static final int MAX_KEYWORD_LENGTH = 30;

	public ClothingSearchCondition {
		// 다중 값은 null·중복을 빼고, 비면 조건 없음(null)으로 맞춘다
		sizes = normalize(sizes);
		colors = normalize(colors);

		// 검색어는 앞뒤 공백을 빼고, 비면 조건 없음으로 본다
		keyword = keyword == null || keyword.isBlank() ? null : keyword.strip();

		// 가격 범위가 뒤집혔거나 검색어가 너무 길면 파라미터 오류
		if (minFee != null && maxFee != null && minFee > maxFee) {
			throw new BaseException(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		}
		if (keyword != null && keyword.length() > MAX_KEYWORD_LENGTH) {
			throw new BaseException(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		}
	}

	/** 조건 없음(대여 가능한 옷 전체). */
	public static ClothingSearchCondition empty() {
		return new ClothingSearchCondition(null, null, null, null, null, null, null);
	}

	private static <T> List<T> normalize(List<T> values) {
		if (values == null) {
			return null;
		}
		List<T> distinct = values.stream().filter(Objects::nonNull).distinct().toList();
		return distinct.isEmpty() ? null : distinct;
	}

}
