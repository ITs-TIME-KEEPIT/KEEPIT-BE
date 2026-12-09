package com.keepit.clothing.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 홈 목록 검색 조건의 값 정리와 규칙 확인(#56).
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

}
