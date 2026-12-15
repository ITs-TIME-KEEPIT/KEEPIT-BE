package com.keepit.clothing.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.clothing.dto.MyClothingCardResponse;
import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.MyClothingListResponse;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.service.MyClothingQueryService;
import com.keepit.global.exception.GlobalExceptionHandler;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 내 옷 목록 API의 요청 파라미터와 응답 형식을 확인한다(보안 필터 없는 standalone 설정, 서비스는 mock).
 */
class MyClothingControllerTest {

	private static final String URL = "/api/v1/users/me/clothes";

	/** 토큰에서 꺼낸 회원 id. 고정값 1이 아닌 값으로 토큰 사용자가 쓰이는지 확인한다. */
	private static final Long LOGIN_USER_ID = 7L;

	private final MyClothingQueryService myClothingQueryService = mock(MyClothingQueryService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
		validator.afterPropertiesSet();
		// @AuthenticationPrincipal을 풀 수 있게 해석기를 등록한다
		mockMvc = MockMvcBuilders.standaloneSetup(new MyClothingController(myClothingQueryService))
				.setControllerAdvice(new GlobalExceptionHandler())
				.setValidator(validator)
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
		// JWT 필터가 하는 일: principal에 회원 id를 넣는다
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(LOGIN_USER_ID, null, List.of()));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	@Test
	@DisplayName("파라미터 없이 부르면 토큰의 회원으로 상태 전체·처음부터·기본 size 20을 조회한다")
	void 기본값() throws Exception {
		when(myClothingQueryService.getMyList(LOGIN_USER_ID, null, null, 20))
				.thenReturn(new MyClothingListResponse(List.of(), null, false));

		mockMvc.perform(get(URL))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.content").isArray())
				.andExpect(jsonPath("$.data.content").isEmpty())
				.andExpect(jsonPath("$.data.nextCursor").value(nullValue()))
				.andExpect(jsonPath("$.data.hasNext").value(false));

		verify(myClothingQueryService).getMyList(LOGIN_USER_ID, null, null, 20);
	}

	@Test
	@DisplayName("status·cursor·size를 그대로 서비스에 넘긴다 (size 최대 50)")
	void 파라미터_전달() throws Exception {
		when(myClothingQueryService.getMyList(LOGIN_USER_ID, ClothingStatus.PAUSED, 37L, 50))
				.thenReturn(new MyClothingListResponse(List.of(), 12L, true));

		mockMvc.perform(get(URL).param("status", "PAUSED").param("cursor", "37").param("size", "50"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.nextCursor").value(12))
				.andExpect(jsonPath("$.data.hasNext").value(true));

		verify(myClothingQueryService).getMyList(LOGIN_USER_ID, ClothingStatus.PAUSED, 37L, 50);
	}

	@Test
	@DisplayName("카드는 배지 판단 재료를 그대로 주고, 시각은 ISO 형식, 없는 값은 null·빈 배열이다")
	void 카드_형식() throws Exception {
		MyClothingCardResponse busy = new MyClothingCardResponse(42L, "/local-images/clothes/a.jpg", "원피스",
				ClothingStatus.AVAILABLE, 2, LocalDateTime.of(2026, 12, 11, 9, 30),
				List.of(new InProgressRental(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16)),
						new InProgressRental(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21))),
				LocalDateTime.of(2026, 12, 5, 18, 0));
		MyClothingCardResponse idle = new MyClothingCardResponse(41L, null, "셔츠", ClothingStatus.PAUSED, 0, null,
				List.of(), null);
		when(myClothingQueryService.getMyList(LOGIN_USER_ID, null, null, 20))
				.thenReturn(new MyClothingListResponse(List.of(busy, idle), null, false));

		mockMvc.perform(get(URL))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.content[0].clothesId").value(42))
				.andExpect(jsonPath("$.data.content[0].thumbnailUrl").value("/local-images/clothes/a.jpg"))
				.andExpect(jsonPath("$.data.content[0].title").value("원피스"))
				.andExpect(jsonPath("$.data.content[0].status").value("AVAILABLE"))
				.andExpect(jsonPath("$.data.content[0].receivedRequestCount").value(2))
				.andExpect(jsonPath("$.data.content[0].pendingResponseDeadline").value("2026-12-11T09:30:00"))
				.andExpect(jsonPath("$.data.content[0].inProgressRentals[0].startDate").value("2026-12-15"))
				.andExpect(jsonPath("$.data.content[0].inProgressRentals[0].endDate").value("2026-12-16"))
				.andExpect(jsonPath("$.data.content[0].inProgressRentals[1].startDate").value("2026-12-20"))
				.andExpect(jsonPath("$.data.content[0].lastCompletedAt").value("2026-12-05T18:00:00"))
				.andExpect(jsonPath("$.data.content[1].thumbnailUrl").value(nullValue()))
				.andExpect(jsonPath("$.data.content[1].status").value("PAUSED"))
				.andExpect(jsonPath("$.data.content[1].receivedRequestCount").value(0))
				.andExpect(jsonPath("$.data.content[1].pendingResponseDeadline").value(nullValue()))
				.andExpect(jsonPath("$.data.content[1].inProgressRentals").isArray())
				.andExpect(jsonPath("$.data.content[1].inProgressRentals").isEmpty())
				.andExpect(jsonPath("$.data.content[1].lastCompletedAt").value(nullValue()));
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"size, 0", "size, 51", "cursor, 0", "cursor, -1", "cursor, abc", "status, SOLD", "status, 1"})
	@DisplayName("size·cursor가 범위를 벗어나거나 status가 AVAILABLE·PAUSED가 아니면 서비스까지 가지 않고 GLOBAL_400_3")
	void 파라미터_오류(String name, String value) throws Exception {
		mockMvc.perform(get(URL).param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(myClothingQueryService);
	}

}
