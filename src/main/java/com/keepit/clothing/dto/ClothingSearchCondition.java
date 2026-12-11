package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
 *   <li>startDate·endDate: 대여 희망 기간(양 끝 포함, 함께 보내야 함, 최대 7일). 그 기간과 하루라도 겹치는
 *       대여 불가 기간이나 진행 중 거래가 있는 옷은 빠진다. 택배 버퍼·예약 간격은 보지 않는다(정확한 판단은 신청 단계)</li>
 * </ul>
 * 형식·범위 오류(minFee > maxFee, 검색어 30자 초과, 날짜 한쪽만·뒤집힌 기간·7일 초과)는 공통 파라미터 오류
 * GLOBAL_400_3으로 끝난다. 시작일이 오늘 이전인지는 시각이 필요해 조회 서비스에서 확인한다.
 */
public record ClothingSearchCondition(
		ClothingCategory category,
		Integer regionId,
		List<ClothingSize> sizes,
		List<Color> colors,
		Integer minFee,
		Integer maxFee,
		String keyword,
		LocalDate startDate,
		LocalDate endDate
) {

	public static final int MAX_KEYWORD_LENGTH = 30;

	/**
	 * 날짜 필터 최대 기간(양 끝 포함 일수). 기획 RENT-410(10/9 확정, 받는 날부터 최대 7일)과 같다.
	 * 대여 파트 RentalSchedulePolicy.MAX_RENTAL_DAYS와 같은 값이어야 하므로, 그쪽이 바뀌면 함께 맞춘다
	 * (대여 파트 코드를 import하지 않고 clothing 쪽 규칙으로 둔다).
	 */
	public static final int MAX_DATE_FILTER_DAYS = 7;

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

		// 날짜는 둘 다 있거나 둘 다 없어야 하고, 시작일 <= 종료일, 양 끝 포함 최대 7일
		if ((startDate == null) != (endDate == null)) {
			throw new BaseException(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		}
		if (startDate != null && (startDate.isAfter(endDate)
				|| ChronoUnit.DAYS.between(startDate, endDate) + 1 > MAX_DATE_FILTER_DAYS)) {
			throw new BaseException(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		}
	}

	/** 날짜 조건이 없는 검색 조건. */
	public ClothingSearchCondition(ClothingCategory category, Integer regionId, List<ClothingSize> sizes,
			List<Color> colors, Integer minFee, Integer maxFee, String keyword) {
		this(category, regionId, sizes, colors, minFee, maxFee, keyword, null, null);
	}

	/** 조건 없음(대여 가능한 옷 전체). */
	public static ClothingSearchCondition empty() {
		return new ClothingSearchCondition(null, null, null, null, null, null, null);
	}

	/** 날짜 필터가 있는지. */
	public boolean hasDateRange() {
		return startDate != null;
	}

	private static <T> List<T> normalize(List<T> values) {
		if (values == null) {
			return null;
		}
		List<T> distinct = values.stream().filter(Objects::nonNull).distinct().toList();
		return distinct.isEmpty() ? null : distinct;
	}

}
