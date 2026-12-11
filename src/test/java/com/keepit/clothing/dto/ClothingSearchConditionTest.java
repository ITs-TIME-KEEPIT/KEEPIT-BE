package com.keepit.clothing.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 홈 목록 검색 조건의 값 정리와 규칙 확인(#56, 날짜 #57).
 */
class ClothingSearchConditionTest {

	private static ClothingSearchCondition of(List<ClothingSize> sizes, List<Color> colors, Integer minFee,
			Integer maxFee, String keyword) {
		return new ClothingSearchCondition(null, null, sizes, colors, minFee, maxFee, keyword);
	}

	@Test
	@DisplayName("다중 값은 null·중복을 빼고 순서를 지키며, 비면 조건 없음(null)")
	void 다중_값_정리() {
		ClothingSearchCondition condition = of(Arrays.asList(ClothingSize.M, null, ClothingSize.S, ClothingSize.M),
				Arrays.asList((Color) null), null, null, null);

		assertThat(condition.sizes()).containsExactly(ClothingSize.M, ClothingSize.S);
		assertThat(condition.colors()).isNull();
		assertThat(of(List.of(), List.of(), null, null, null).sizes()).isNull();
	}

	@Test
	@DisplayName("검색어는 앞뒤 공백을 빼고, 비거나 공백뿐이면 조건 없음(null)")
	void 검색어_정리() {
		assertThat(of(null, null, null, null, "  린넨 셔츠 ").keyword()).isEqualTo("린넨 셔츠");
		assertThat(of(null, null, null, null, "   ").keyword()).isNull();
		assertThat(of(null, null, null, null, "").keyword()).isNull();
		assertThat(ClothingSearchCondition.empty().keyword()).isNull();
	}

	@Test
	@DisplayName("검색어는 공백을 뺀 뒤 30자까지 되고, 31자면 GLOBAL_400_3")
	void 검색어_길이() {
		String thirty = "가".repeat(30);

		assertThat(of(null, null, null, null, "  " + thirty + "  ").keyword()).isEqualTo(thirty);
		assertThatThrownBy(() -> of(null, null, null, null, thirty + "가"))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
	}

	@Test
	@DisplayName("최소 가격이 최대 가격보다 크면 GLOBAL_400_3, 같거나 한쪽만 있으면 통과")
	void 가격_범위() {
		assertThatThrownBy(() -> of(null, null, 20001, 20000, null))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		assertThat(of(null, null, 20000, 20000, null).minFee()).isEqualTo(20000);
		assertThat(of(null, null, 30000, null, null).maxFee()).isNull();
		assertThat(of(null, null, null, 0, null).maxFee()).isZero();
	}

	private static ClothingSearchCondition dates(LocalDate startDate, LocalDate endDate) {
		return new ClothingSearchCondition(null, null, null, null, null, null, null, startDate, endDate);
	}

	@Test
	@DisplayName("날짜는 둘 다 있거나 둘 다 없어야 하고, 한쪽만 있으면 GLOBAL_400_3")
	void 날짜_한쪽만() {
		LocalDate day = LocalDate.of(2026, 12, 12);

		assertThatThrownBy(() -> dates(day, null))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		assertThatThrownBy(() -> dates(null, day))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		assertThat(dates(null, null).hasDateRange()).isFalse();
		assertThat(ClothingSearchCondition.empty().hasDateRange()).isFalse();
	}

	@Test
	@DisplayName("시작일이 종료일보다 뒤면 GLOBAL_400_3, 같은 날 하루는 통과")
	void 날짜_순서() {
		LocalDate day = LocalDate.of(2026, 12, 12);

		assertThatThrownBy(() -> dates(day.plusDays(1), day))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		assertThat(dates(day, day).hasDateRange()).isTrue();
	}

	@Test
	@DisplayName("기간은 양 끝 포함 7일까지 되고 8일이면 GLOBAL_400_3 (RENT-410)")
	void 날짜_최대_기간() {
		LocalDate start = LocalDate.of(2026, 12, 28);

		assertThat(ClothingSearchCondition.MAX_DATE_FILTER_DAYS).isEqualTo(7);
		assertThat(dates(start, start.plusDays(6)).endDate()).as("해를 넘겨 7일").isEqualTo(LocalDate.of(2027, 1, 3));
		assertThatThrownBy(() -> dates(start, start.plusDays(7)))
				.isInstanceOf(BaseException.class)
				.extracting("responseCode").isEqualTo(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
	}

}
