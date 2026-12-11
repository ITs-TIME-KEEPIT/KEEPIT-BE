package com.keepit.clothing.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.clothing.dto.ClothingCountResponse;
import com.keepit.clothing.dto.ClothingCreateRequest;
import com.keepit.clothing.dto.ClothingDetailResponse;
import com.keepit.clothing.dto.ClothingIdResponse;
import com.keepit.clothing.dto.ClothingListResponse;
import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.dto.ClothingUpdateRequest;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.clothing.service.ClothingManageService;
import com.keepit.clothing.service.ClothingQueryService;
import com.keepit.clothing.service.ClothingService;
import com.keepit.global.exception.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class ClothingControllerTest {

	private static final String URL = "/api/v1/clothes";

	/** 토큰에서 꺼낸 회원 id. 고정값 1이 아닌 값으로 토큰 사용자가 쓰이는지 확인한다. */
	private static final Long LOGIN_USER_ID = 7L;

	private static final String VALID_BODY = """
			{
			  "title": "하객룩 네이비 원피스",
			  "description": "한 번 입었어요",
			  "category": "DRESS",
			  "size": "M",
			  "colors": ["NAVY"],
			  "measurement": {"totalLength": 105.0, "shoulderWidth": 36.5, "chestWidth": 44.0, "waistWidth": 34.0},
			  "hasDefect": true,
			  "defectDescription": "밑단 안쪽 올 풀림",
			  "regionId": 14,
			  "rentalFee": 25000,
			  "deliveryAvailable": true,
			  "deliveryFee": 3500,
			  "laundryBy": "BORROWER",
			  "laundryMethod": "DRY_CLEAN",
			  "unavailablePeriods": [{"startDate": "2026-12-24", "endDate": "2026-12-26"}],
			  "photos": [
			    {"imageId": 101, "photoPart": "FRONT", "sortOrder": 0},
			    {"imageId": 102, "photoPart": "BACK", "sortOrder": 1},
			    {"imageId": 103, "photoPart": "LABEL", "sortOrder": 2},
			    {"imageId": 105, "photoPart": "DEFECT", "sortOrder": 3}
			  ]
			}
			""";

	private final ClothingService clothingService = mock(ClothingService.class);
	private final ClothingQueryService clothingQueryService = mock(ClothingQueryService.class);
	private final ClothingManageService clothingManageService = mock(ClothingManageService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
		validator.afterPropertiesSet();
		// @AuthenticationPrincipal을 풀 수 있게 해석기를 등록한다
		mockMvc = MockMvcBuilders.standaloneSetup(new ClothingController(clothingService, clothingQueryService,
				clothingManageService))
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

	private org.springframework.test.web.servlet.ResultActions postBody(String body) throws Exception {
		return mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	@DisplayName("등록에 성공하면 201과 clothesId를 돌려주고 토큰의 회원으로 등록한다")
	void 등록_성공_201() throws Exception {
		when(clothingService.register(eq(LOGIN_USER_ID), any(ClothingCreateRequest.class))).thenReturn(42L);

		postBody(VALID_BODY)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_201"))
				.andExpect(jsonPath("$.httpStatus").value(201))
				.andExpect(jsonPath("$.data.clothesId").value(42));

		verify(clothingService).register(eq(LOGIN_USER_ID), any(ClothingCreateRequest.class));
	}

	@Test
	@DisplayName("제목이 한 글자면 서비스까지 가지 않고 GLOBAL_400_2")
	void 제목_길이() throws Exception {
		postBody(VALID_BODY.replace("\"하객룩 네이비 원피스\"", "\"옷\""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("제목 길이가 올바르지 않습니다."));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("컬러가 세 개면 GLOBAL_400_2")
	void 컬러_개수() throws Exception {
		postBody(VALID_BODY.replace("[\"NAVY\"]", "[\"NAVY\", \"BLACK\", \"WHITE\"]"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("컬러 개수가 올바르지 않습니다."));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("실측 값이 음수이거나 소수 둘째 자리까지 있으면 GLOBAL_400_2")
	void 실측_범위_오류() throws Exception {
		postBody(VALID_BODY.replace("\"totalLength\": 105.0", "\"totalLength\": -0.1"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("실측 값이 올바르지 않습니다."));
		postBody(VALID_BODY.replace("\"totalLength\": 105.0", "\"totalLength\": 105.25"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("실측 값 0(0.0)은 허용해 서비스까지 간다")
	void 실측_0_허용() throws Exception {
		when(clothingService.register(eq(LOGIN_USER_ID), any(ClothingCreateRequest.class))).thenReturn(42L);

		postBody(VALID_BODY.replace("\"totalLength\": 105.0", "\"totalLength\": 0.0")
						.replace("\"shoulderWidth\": 36.5", "\"shoulderWidth\": 0"))
				.andExpect(status().isCreated());

		verify(clothingService).register(eq(LOGIN_USER_ID), any(ClothingCreateRequest.class));
	}

	@Test
	@DisplayName("대여료가 0원이면 GLOBAL_400_2")
	void 대여료_최소값() throws Exception {
		postBody(VALID_BODY.replace("\"rentalFee\": 25000", "\"rentalFee\": 0"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("사진 순서가 없으면 GLOBAL_400_2")
	void 사진_순서_필수() throws Exception {
		postBody(VALID_BODY.replace("{\"imageId\": 101, \"photoPart\": \"FRONT\", \"sortOrder\": 0}",
						"{\"imageId\": 101, \"photoPart\": \"FRONT\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("사진 설명(100자 이하)은 서비스까지 그대로 전달하고, 설명이 없는 사진도 받는다")
	void 사진_설명_전달() throws Exception {
		when(clothingService.register(eq(LOGIN_USER_ID), any(ClothingCreateRequest.class))).thenReturn(42L);
		String description = "가".repeat(100);

		postBody(VALID_BODY.replace("{\"imageId\": 101, \"photoPart\": \"FRONT\", \"sortOrder\": 0}",
						"{\"imageId\": 101, \"photoPart\": \"FRONT\", \"sortOrder\": 0, \"description\": \""
								+ description + "\"}"))
				.andExpect(status().isCreated());

		verify(clothingService).register(eq(LOGIN_USER_ID), argThat(request ->
				description.equals(request.photos().get(0).description())
						&& request.photos().get(1).description() == null));
	}

	@Test
	@DisplayName("사진 설명이 100자를 넘으면 서비스까지 가지 않고 GLOBAL_400_2")
	void 사진_설명_길이() throws Exception {
		postBody(VALID_BODY.replace("{\"imageId\": 101, \"photoPart\": \"FRONT\", \"sortOrder\": 0}",
						"{\"imageId\": 101, \"photoPart\": \"FRONT\", \"sortOrder\": 0, \"description\": \""
								+ "가".repeat(101) + "\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("사진 설명 길이가 올바르지 않습니다."));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("없는 카테고리 값이면 GLOBAL_400_2")
	void 잘못된_enum() throws Exception {
		postBody(VALID_BODY.replace("\"DRESS\"", "\"SHOES\""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"));

		verifyNoInteractions(clothingService);
	}

	@Test
	@DisplayName("서비스의 옷 예외는 해당 코드와 메시지로 응답한다")
	void 서비스_예외_응답() throws Exception {
		when(clothingService.register(any(), any()))
				.thenThrow(new ClothingException(ClothingErrorCode.REQUIRED_PHOTO_PART_MISSING));

		postBody(VALID_BODY)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value("CLOTHING_400_4"))
				.andExpect(jsonPath("$.message").value("전면·후면·라벨 사진이 모두 필요합니다."));
	}

	@Test
	@DisplayName("목록은 커서 없이 기본 size 20으로 조회하고 200과 nextCursor·hasNext를 돌려준다")
	void 목록_기본값() throws Exception {
		when(clothingQueryService.getList(ClothingSearchCondition.empty(), null, 20))
				.thenReturn(new ClothingListResponse(List.of(), null, false));

		mockMvc.perform(get(URL))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.content").isArray())
				.andExpect(jsonPath("$.data.nextCursor").value(nullValue()))
				.andExpect(jsonPath("$.data.hasNext").value(false))
				.andExpect(jsonPath("$.data.page").doesNotHaveJsonPath());
	}

	@Test
	@DisplayName("카테고리·cursor·size를 그대로 서비스에 넘긴다 (size 최대 50)")
	void 목록_파라미터_전달() throws Exception {
		when(clothingQueryService.getList(categoryOnly(ClothingCategory.DRESS), 37L, 50))
				.thenReturn(new ClothingListResponse(List.of(), 12L, true));

		mockMvc.perform(get(URL).param("category", "DRESS").param("cursor", "37").param("size", "50"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.nextCursor").value(12))
				.andExpect(jsonPath("$.data.hasNext").value(true));

		verify(clothingQueryService).getList(categoryOnly(ClothingCategory.DRESS), 37L, 50);
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"size, 0", "size, 51", "cursor, 0", "cursor, -1", "cursor, abc"})
	@DisplayName("size·cursor가 범위를 벗어나거나 숫자가 아니면 서비스까지 가지 않고 GLOBAL_400_3")
	void 목록_파라미터_범위_오류(String name, String value) throws Exception {
		mockMvc.perform(get(URL).param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingQueryService);
	}

	@Test
	@DisplayName("필터 파라미터를 조건 하나로 모아 넘긴다(다중 값은 반복 파라미터, 검색어는 앞뒤 공백 제거)")
	void 목록_필터_파라미터_전달() throws Exception {
		ClothingSearchCondition condition = new ClothingSearchCondition(ClothingCategory.TOP, 14,
				List.of(ClothingSize.S, ClothingSize.M), List.of(Color.BLACK, Color.NAVY), 0, 20000, "셔츠");
		when(clothingQueryService.getList(condition, null, 20))
				.thenReturn(new ClothingListResponse(List.of(), null, false));

		mockMvc.perform(get(URL).param("category", "TOP").param("regionId", "14")
						.param("sizes", "S").param("sizes", "M").param("sizes", "S")
						.param("colors", "BLACK").param("colors", "NAVY")
						.param("minFee", "0").param("maxFee", "20000").param("keyword", "  셔츠 "))
				.andExpect(status().isOk());

		verify(clothingQueryService).getList(condition, null, 20);
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"regionId, 0", "regionId, abc", "regionId, 2147483648", "minFee, -1", "maxFee, -1", "minFee, abc", "sizes, XXL",
			"colors, GOLD", "category, SHOES"})
	@DisplayName("필터 값이 범위를 벗어나거나 형식이 틀리면 목록·개수 모두 GLOBAL_400_3")
	void 필터_파라미터_형식_오류(String name, String value) throws Exception {
		mockMvc.perform(get(URL).param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		mockMvc.perform(get(URL + "/count").param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingQueryService);
	}

	@Test
	@DisplayName("최소 가격이 최대 가격보다 크거나 검색어가 30자를 넘으면 목록·개수 모두 GLOBAL_400_3")
	void 필터_값_규칙_오류() throws Exception {
		String keyword31 = "가".repeat(31);
		for (String path : List.of(URL, URL + "/count")) {
			mockMvc.perform(get(path).param("minFee", "20001").param("maxFee", "20000"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
			mockMvc.perform(get(path).param("keyword", keyword31))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		}

		verifyNoInteractions(clothingQueryService);
	}

	@Test
	@DisplayName("날짜는 yyyy-MM-dd로 받아 목록·개수 조건에 함께 넘긴다")
	void 날짜_파라미터_전달() throws Exception {
		ClothingSearchCondition condition = new ClothingSearchCondition(null, null, null, null, null, null, null,
				LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 18));
		when(clothingQueryService.getList(condition, null, 20))
				.thenReturn(new ClothingListResponse(List.of(), null, false));
		when(clothingQueryService.count(condition)).thenReturn(new ClothingCountResponse(2));

		mockMvc.perform(get(URL).param("startDate", "2026-12-12").param("endDate", "2026-12-18"))
				.andExpect(status().isOk());
		mockMvc.perform(get(URL + "/count").param("startDate", "2026-12-12").param("endDate", "2026-12-18"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.count").value(2));

		verify(clothingQueryService).getList(condition, null, 20);
		verify(clothingQueryService).count(condition);
	}

	@ParameterizedTest(name = "startDate={0}, endDate={1}")
	@CsvSource(value = {"2026-12-12, NULL", "NULL, 2026-12-12", "2026-12-13, 2026-12-12", "2026-12-12, 2026-12-19",
			"2026-13-01, 2026-12-12", "abc, 2026-12-12", "2026/12/12, 2026/12/13"}, nullValues = "NULL")
	@DisplayName("날짜를 한쪽만 보내거나, 뒤집혔거나, 7일을 넘거나, 형식이 틀리면 목록·개수 모두 GLOBAL_400_3")
	void 날짜_파라미터_오류(String startDate, String endDate) throws Exception {
		for (String path : List.of(URL, URL + "/count")) {
			var request = get(path);
			if (startDate != null) {
				request.param("startDate", startDate);
			}
			if (endDate != null) {
				request.param("endDate", endDate);
			}
			mockMvc.perform(request)
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		}

		verifyNoInteractions(clothingQueryService);
	}

	@Test
	@DisplayName("개수는 목록과 같은 조건으로 서비스에 넘기고 200과 count를 돌려준다")
	void 개수_조회() throws Exception {
		ClothingSearchCondition condition = new ClothingSearchCondition(null, null, List.of(ClothingSize.L),
				List.of(Color.RED), null, 30000, null);
		when(clothingQueryService.count(condition)).thenReturn(new ClothingCountResponse(7));

		mockMvc.perform(get(URL + "/count").param("sizes", "L").param("colors", "RED").param("maxFee", "30000")
						.param("keyword", "   "))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.count").value(7));

		verify(clothingQueryService).count(condition);
	}

	/** 카테고리만 고른 검색 조건(기존 목록 테스트용). */
	private static ClothingSearchCondition categoryOnly(ClothingCategory category) {
		return new ClothingSearchCondition(category, null, null, null, null, null, null);
	}

	@Test
	@DisplayName("상세는 200과 함께 시각을 ISO 형식(오프셋 없음)으로 준다")
	void 상세_조회() throws Exception {
		ClothingDetailResponse detail = new ClothingDetailResponse(42L, ClothingStatus.PAUSED, "원피스", null,
				ClothingCategory.DRESS, ClothingSize.M,
				new ClothingDetailResponse.Measurement(new BigDecimal("105.0"), null, null, null, null, null, null, null),
				List.of(Color.NAVY), false, null, new RegionResponse(14, "서울", "마포구"), 25000, false, null,
				LaundryBy.BORROWER, LaundryMethod.DRY_CLEAN,
				List.of(new ClothingDetailResponse.UnavailablePeriod(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 26))),
				List.of(new ClothingDetailResponse.Photo(7L, PhotoPart.FRONT, 0, "/local-images/clothes/a.jpg",
						"앞면 단추가 살짝 헐거워요", LocalDateTime.of(2026, 11, 19, 21, 40, 3, 512004000)),
						new ClothingDetailResponse.Photo(8L, PhotoPart.BACK, 1, "/local-images/clothes/b.jpg",
								null, LocalDateTime.of(2026, 11, 19, 21, 40, 5))),
				new ClothingDetailResponse.Owner(1L, "옷장주인", null),
				LocalDateTime.of(2026, 11, 19, 21, 49, 22));
		when(clothingQueryService.getDetail(42L)).thenReturn(detail);

		mockMvc.perform(get(URL + "/42"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.clothesId").value(42))
				.andExpect(jsonPath("$.data.status").value("PAUSED"))
				.andExpect(jsonPath("$.data.region.sigungu").value("마포구"))
				.andExpect(jsonPath("$.data.measurement.totalLength").value(105.0))
				.andExpect(jsonPath("$.data.measurement.hemWidth").doesNotExist())
				.andExpect(jsonPath("$.data.unavailablePeriods[0].startDate").value("2026-12-24"))
				.andExpect(jsonPath("$.data.photos[0].serverReceivedAt").value("2026-11-19T21:40:03.512004"))
				.andExpect(jsonPath("$.data.photos[0].photoId").value(7))
				.andExpect(jsonPath("$.data.photos[0].description").value("앞면 단추가 살짝 헐거워요"))
				.andExpect(jsonPath("$.data.photos[1].description").value(nullValue()))
				.andExpect(jsonPath("$.data.owner.nickname").value("옷장주인"))
				.andExpect(jsonPath("$.data.createdAt").value("2026-11-19T21:49:22"));
	}

	@Test
	@DisplayName("없거나 삭제된 옷이면 404와 CLOTHING_404_1")
	void 상세_없음() throws Exception {
		when(clothingQueryService.getDetail(99L))
				.thenThrow(new ClothingException(ClothingErrorCode.CLOTHING_NOT_FOUND));

		mockMvc.perform(get(URL + "/99"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("CLOTHING_404_1"))
				.andExpect(jsonPath("$.message").value("옷을 찾을 수 없습니다."));
	}

	@Test
	@DisplayName("옷 id가 숫자가 아니면 GLOBAL_400_3")
	void 상세_잘못된_id() throws Exception {
		mockMvc.perform(get(URL + "/abc"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingQueryService);
	}

	@Test
	@DisplayName("없는 카테고리 값이면 GLOBAL_400_3")
	void 목록_잘못된_카테고리() throws Exception {
		mockMvc.perform(get(URL).param("category", "SHOES"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingQueryService);
	}

	private org.springframework.test.web.servlet.ResultActions patchStatus(String clothesId, String body)
			throws Exception {
		return mockMvc.perform(patch(URL + "/" + clothesId + "/rental-status")
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	@DisplayName("대여 중지에 성공하면 200과 clothesId·status를 돌려주고 토큰의 회원으로 처리한다")
	void 대여_상태_변경_성공() throws Exception {
		when(clothingManageService.changeRentalStatus(LOGIN_USER_ID, 42L, ClothingStatus.PAUSED))
				.thenReturn(new ClothingRentalStatusResponse(42L, ClothingStatus.PAUSED));

		patchStatus("42", "{\"status\": \"PAUSED\"}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.clothesId").value(42))
				.andExpect(jsonPath("$.data.status").value("PAUSED"));

		verify(clothingManageService).changeRentalStatus(LOGIN_USER_ID, 42L, ClothingStatus.PAUSED);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {
			"목록에 없는 값|{\"status\": \"SOLD\"}",
			"소문자|{\"status\": \"paused\"}"})
	@DisplayName("status가 목록에 없는 값이면 서비스까지 가지 않고 GLOBAL_400_2")
	void 대여_상태_잘못된_값(String name, String body) throws Exception {
		patchStatus("42", body)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"));

		verifyNoInteractions(clothingManageService);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {"빈 객체|{}", "null|{\"status\": null}"})
	@DisplayName("status가 없으면 GLOBAL_400_2와 필드 안내 문구")
	void 대여_상태_누락(String name, String body) throws Exception {
		patchStatus("42", body)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("대여 상태를 선택해 주세요."));

		verifyNoInteractions(clothingManageService);
	}

	@Test
	@DisplayName("옷 id가 숫자가 아니면 GLOBAL_400_3")
	void 대여_상태_잘못된_id() throws Exception {
		patchStatus("abc", "{\"status\": \"PAUSED\"}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingManageService);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"NOT_CLOTHING_OWNER, 403, CLOTHING_403_1", "CLOTHING_NOT_FOUND, 404, CLOTHING_404_1"})
	@DisplayName("남의 옷이면 403 CLOTHING_403_1, 없거나 삭제된 옷이면 404 CLOTHING_404_1")
	void 대여_상태_권한_없음_또는_없음(ClothingErrorCode errorCode, int httpStatus, String code) throws Exception {
		when(clothingManageService.changeRentalStatus(LOGIN_USER_ID, 42L, ClothingStatus.AVAILABLE))
				.thenThrow(new ClothingException(errorCode));

		patchStatus("42", "{\"status\": \"AVAILABLE\"}")
				.andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.code").value(code));
	}

	@Test
	@DisplayName("옷 삭제에 성공하면 200이고 data는 없으며 토큰의 회원으로 처리한다")
	void 옷_삭제_성공() throws Exception {
		mockMvc.perform(delete(URL + "/42"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data").value(nullValue()));

		verify(clothingManageService).delete(LOGIN_USER_ID, 42L);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"NOT_CLOTHING_OWNER, 403, CLOTHING_403_1", "CLOTHING_NOT_FOUND, 404, CLOTHING_404_1",
			"CLOTHING_IN_PROGRESS_RENTAL, 409, CLOTHING_409_1"})
	@DisplayName("남의 옷 403, 없거나 이미 삭제된 옷 404, 진행 중 거래가 있으면 409")
	void 옷_삭제_실패(ClothingErrorCode errorCode, int httpStatus, String code) throws Exception {
		doThrow(new ClothingException(errorCode)).when(clothingManageService).delete(LOGIN_USER_ID, 42L);

		mockMvc.perform(delete(URL + "/42"))
				.andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.code").value(code));
	}

	@Test
	@DisplayName("삭제할 옷 id가 숫자가 아니면 GLOBAL_400_3")
	void 옷_삭제_잘못된_id() throws Exception {
		mockMvc.perform(delete(URL + "/abc"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingManageService);
	}

	/** 옷 수정 요청 본문. 하자 여부(hasDefect)를 넣어도 받지 않는 필드라 무시된다. */
	private static final String VALID_UPDATE_BODY = """
			{
			  "title": "수정한 원피스",
			  "description": "두 번 입었어요",
			  "category": "DRESS",
			  "size": "M",
			  "colors": ["NAVY", "BLACK"],
			  "measurement": {"totalLength": 105.0},
			  "hasDefect": false,
			  "defectDescription": "밑단 안쪽 올 풀림",
			  "regionId": 14,
			  "rentalFee": 27000,
			  "deliveryAvailable": false,
			  "laundryBy": "BORROWER",
			  "unavailablePeriods": [{"startDate": "2026-12-24", "endDate": "2026-12-26"}],
			  "photos": [{"photoId": 301, "description": "앞면 보풀"}]
			}
			""";

	private org.springframework.test.web.servlet.ResultActions putUpdate(String clothesId, String body)
			throws Exception {
		return mockMvc.perform(put(URL + "/" + clothesId).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	@DisplayName("옷 수정에 성공하면 200과 clothesId를 주고, 토큰의 회원·요청 값으로 서비스를 부른다(hasDefect는 무시)")
	void 옷_수정_성공() throws Exception {
		when(clothingManageService.update(eq(LOGIN_USER_ID), eq(42L), any(ClothingUpdateRequest.class)))
				.thenReturn(new ClothingIdResponse(42L));

		putUpdate("42", VALID_UPDATE_BODY)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.clothesId").value(42));

		verify(clothingManageService).update(eq(LOGIN_USER_ID), eq(42L), argThat(request ->
				request.title().equals("수정한 원피스")
						&& request.colors().size() == 2
						&& request.photos().size() == 1
						&& request.photos().get(0).photoId() == 301L
						&& "앞면 보풀".equals(request.photos().get(0).description())));
	}

	@Test
	@DisplayName("photos를 보내지 않아도 된다(사진 설명은 그대로)")
	void 옷_수정_사진_생략() throws Exception {
		when(clothingManageService.update(eq(LOGIN_USER_ID), eq(42L), any(ClothingUpdateRequest.class)))
				.thenReturn(new ClothingIdResponse(42L));

		putUpdate("42", VALID_UPDATE_BODY.replace(",\n  \"photos\": [{\"photoId\": 301, \"description\": \"앞면 보풀\"}]", ""))
				.andExpect(status().isOk());

		verify(clothingManageService).update(eq(LOGIN_USER_ID), eq(42L),
				argThat(request -> request.photos() == null && request.photosOrEmpty().isEmpty()));
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {
			"제목 1자|\"title\": \"수정한 원피스\"|\"title\": \"수\"|제목 길이가 올바르지 않습니다.",
			"카테고리 없음|\"category\": \"DRESS\"|\"category\": null|카테고리를 선택해 주세요.",
			"컬러 3개|\"colors\": [\"NAVY\", \"BLACK\"]|\"colors\": [\"NAVY\", \"BLACK\", \"WHITE\"]|컬러 개수가 올바르지 않습니다.",
			"사진 id 없음|\"photoId\": 301|\"photoId\": null|사진을 선택해 주세요."})
	@DisplayName("단일 필드 규칙은 등록과 같은 문구의 GLOBAL_400_2")
	void 옷_수정_필드_검증(String name, String from, String to, String message) throws Exception {
		putUpdate("42", VALID_UPDATE_BODY.replace(from, to))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value(message));

		verifyNoInteractions(clothingManageService);
	}

	@Test
	@DisplayName("사진 설명이 100자를 넘으면 GLOBAL_400_2")
	void 옷_수정_사진_설명_길이() throws Exception {
		putUpdate("42", VALID_UPDATE_BODY.replace("앞면 보풀", "가".repeat(101)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("사진 설명 길이가 올바르지 않습니다."));

		verifyNoInteractions(clothingManageService);
	}

	@Test
	@DisplayName("수정할 옷 id가 숫자가 아니면 GLOBAL_400_3")
	void 옷_수정_잘못된_id() throws Exception {
		putUpdate("abc", VALID_UPDATE_BODY)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(clothingManageService);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"NOT_CLOTHING_OWNER, 403, CLOTHING_403_1", "CLOTHING_NOT_FOUND, 404, CLOTHING_404_1",
			"UNUSABLE_IMAGE, 400, CLOTHING_400_11"})
	@DisplayName("남의 옷 403, 없거나 삭제된 옷 404, 이 옷의 사진이 아니면 400 CLOTHING_400_11")
	void 옷_수정_실패(ClothingErrorCode errorCode, int httpStatus, String code) throws Exception {
		when(clothingManageService.update(eq(LOGIN_USER_ID), eq(42L), any(ClothingUpdateRequest.class)))
				.thenThrow(new ClothingException(errorCode));

		putUpdate("42", VALID_UPDATE_BODY)
				.andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.code").value(code));
	}

}
