package com.keepit.clothing.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.dto.UserClothingCardResponse;
import com.keepit.clothing.dto.UserClothingListResponse;
import com.keepit.clothing.dto.UserClothingTab;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.service.UserClothingQueryService;
import com.keepit.global.exception.GlobalExceptionHandler;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 프로필 올린 옷 목록 API의 요청 파라미터와 응답 형식을 확인한다(보안 필터 없는 standalone 설정, 서비스는 mock).
 */
class UserClothingControllerTest {

	private static final String URL = "/api/v1/users/5/clothes";

	private final UserClothingQueryService userClothingQueryService = mock(UserClothingQueryService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
		validator.afterPropertiesSet();
		mockMvc = MockMvcBuilders.standaloneSetup(new UserClothingController(userClothingQueryService))
				.setControllerAdvice(new GlobalExceptionHandler())
				.setValidator(validator)
				.build();
	}

	@Test
	@DisplayName("파라미터 없이 부르면 경로의 회원으로 대여 가능 탭·처음부터·기본 size 20을 조회한다")
	void 기본값() throws Exception {
		when(userClothingQueryService.getUserList(5L, UserClothingTab.AVAILABLE, null, 20))
				.thenReturn(new UserClothingListResponse(List.of(), null, false, 0, 0));

		mockMvc.perform(get(URL))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.content").isEmpty())
				.andExpect(jsonPath("$.data.nextCursor").value(nullValue()))
				.andExpect(jsonPath("$.data.hasNext").value(false))
				.andExpect(jsonPath("$.data.availableCount").value(0))
				.andExpect(jsonPath("$.data.unavailableCount").value(0));

		verify(userClothingQueryService).getUserList(5L, UserClothingTab.AVAILABLE, null, 20);
	}

	@Test
	@DisplayName("tab·cursor·size를 그대로 서비스에 넘긴다 (size 최대 50)")
	void 파라미터_전달() throws Exception {
		when(userClothingQueryService.getUserList(5L, UserClothingTab.UNAVAILABLE, 37L, 50))
				.thenReturn(new UserClothingListResponse(List.of(), 12L, true, 4, 3));

		mockMvc.perform(get(URL).param("tab", "UNAVAILABLE").param("cursor", "37").param("size", "50"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.nextCursor").value(12))
				.andExpect(jsonPath("$.data.hasNext").value(true))
				.andExpect(jsonPath("$.data.availableCount").value(4))
				.andExpect(jsonPath("$.data.unavailableCount").value(3));

		verify(userClothingQueryService).getUserList(5L, UserClothingTab.UNAVAILABLE, 37L, 50);
	}

	@Test
	@DisplayName("카드는 홈 카드 필드와 status·inProgressRentals를 주고, 시각은 ISO 형식이다")
	void 카드_형식() throws Exception {
		UserClothingCardResponse card = new UserClothingCardResponse(42L, "/local-images/clothes/a.jpg", "원피스",
				ClothingCategory.DRESS, ClothingSize.M, new RegionResponse(14, "서울", "마포구"), 25000,
				LaundryBy.BORROWER, true, LocalDateTime.of(2026, 11, 19, 21, 49, 22), ClothingStatus.AVAILABLE,
				List.of(new InProgressRental(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16))));
		when(userClothingQueryService.getUserList(5L, UserClothingTab.UNAVAILABLE, null, 20))
				.thenReturn(new UserClothingListResponse(List.of(card), null, false, 0, 1));

		mockMvc.perform(get(URL).param("tab", "UNAVAILABLE"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.content[0].clothesId").value(42))
				.andExpect(jsonPath("$.data.content[0].thumbnailUrl").value("/local-images/clothes/a.jpg"))
				.andExpect(jsonPath("$.data.content[0].title").value("원피스"))
				.andExpect(jsonPath("$.data.content[0].category").value("DRESS"))
				.andExpect(jsonPath("$.data.content[0].size").value("M"))
				.andExpect(jsonPath("$.data.content[0].region.sigungu").value("마포구"))
				.andExpect(jsonPath("$.data.content[0].rentalFee").value(25000))
				.andExpect(jsonPath("$.data.content[0].laundryBy").value("BORROWER"))
				.andExpect(jsonPath("$.data.content[0].deliveryAvailable").value(true))
				.andExpect(jsonPath("$.data.content[0].createdAt").value("2026-11-19T21:49:22"))
				.andExpect(jsonPath("$.data.content[0].status").value("AVAILABLE"))
				.andExpect(jsonPath("$.data.content[0].inProgressRentals[0].startDate").value("2026-12-15"))
				.andExpect(jsonPath("$.data.content[0].inProgressRentals[0].endDate").value("2026-12-16"));
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"size, 0", "size, 51", "cursor, 0", "cursor, abc", "tab, PAUSED", "tab, 1"})
	@DisplayName("size·cursor가 범위를 벗어나거나 tab이 AVAILABLE·UNAVAILABLE이 아니면 서비스까지 가지 않고 GLOBAL_400_3")
	void 파라미터_오류(String name, String value) throws Exception {
		mockMvc.perform(get(URL).param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(userClothingQueryService);
	}

	@Test
	@DisplayName("userId가 숫자가 아니면 GLOBAL_400_3")
	void 회원_id_형식() throws Exception {
		mockMvc.perform(get("/api/v1/users/abc/clothes"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(userClothingQueryService);
	}

}
