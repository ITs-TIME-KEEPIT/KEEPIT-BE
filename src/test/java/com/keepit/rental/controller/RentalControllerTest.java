package com.keepit.rental.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.global.exception.GlobalExceptionHandler;
import com.keepit.rental.dto.RentalAcceptResult;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.rental.dto.CheckpointPhotoUploadRequest;
import com.keepit.rental.dto.MyRentalListResponse;
import com.keepit.rental.dto.MyRentalResponse;
import com.keepit.rental.dto.MyRentalRole;
import com.keepit.rental.dto.MyRentalTabsResponse;
import com.keepit.rental.dto.RentalAvailabilityResponse;
import com.keepit.rental.dto.RentalCheckpointResponse;
import com.keepit.rental.dto.RentalDetailResponse;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalNextAction;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.service.MyRentalService;
import com.keepit.rental.service.RentalCheckpointService;
import com.keepit.rental.service.RentalService;
import com.keepit.rental.service.UnavailableReason;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RentalControllerTest {

	// 로그인한 사용자 id. 테스트마다 loginAs로 누가 요청하는지 정한다.
	private static final Long OWNER_ID = 101L;
	private static final Long BORROWER_ID = 202L;

	private final RentalService rentalService = mock(RentalService.class);
	private final RentalCheckpointService checkpointService = mock(RentalCheckpointService.class);
	private final MyRentalService myRentalService = mock(MyRentalService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.standaloneSetup(new RentalController(rentalService, checkpointService, myRentalService))
				.setControllerAdvice(new GlobalExceptionHandler())
				// @AuthenticationPrincipal을 풀 수 있게 해석기를 등록한다
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
		loginAs(BORROWER_ID);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	private void loginAs(Long userId) {
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(userId, null, List.of()));
	}

	@Test
	void 대여_신청은_201과_새_대여_id를_돌려주고_로그인한_대여자로_신청한다() throws Exception {
		when(rentalService.request(any(), any(), any(), any(), eq(true))).thenReturn(55L);

		mockMvc.perform(post("/api/v1/clothes/10/rentals")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"startDate":"2026-11-20","endDate":"2026-11-22","tradeMethod":"DIRECT","rulesAgreed":true}
								"""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_201"))
				.andExpect(jsonPath("$.data.rentalId").value(55));

		verify(rentalService).request(BORROWER_ID, 10L,
				new RentalPeriod(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22)), TradeMethod.DIRECT, true);
	}

	@Test
	void 필수값이_없으면_서비스까지_가지_않고_400() throws Exception {
		mockMvc.perform(post("/api/v1/clothes/10/rentals")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"endDate":"2026-11-22","tradeMethod":"DIRECT","rulesAgreed":true}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_2"))
				.andExpect(jsonPath("$.message").value("받는 날을 선택해 주세요."));

		verifyNoInteractions(rentalService);
	}

	@Test
	void 돌려주는_날이_받는_날보다_앞서면_대여_에러_코드로_400() throws Exception {
		mockMvc.perform(post("/api/v1/clothes/10/rental-quotes")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"startDate":"2026-11-22","endDate":"2026-11-20","tradeMethod":"DIRECT"}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("RENTAL_400_1"));
	}

	@Test
	void 서비스의_대여_예외는_해당_코드와_상태로_응답한다() throws Exception {
		when(rentalService.request(any(), any(), any(), any(), any(Boolean.class)))
				.thenThrow(new RentalException(RentalErrorCode.RENTAL_PERIOD_ALREADY_RESERVED));

		mockMvc.perform(post("/api/v1/clothes/10/rentals")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"startDate":"2026-11-20","endDate":"2026-11-22","tradeMethod":"DIRECT","rulesAgreed":true}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value("RENTAL_409_2"))
				.andExpect(jsonPath("$.message").value("이미 예약된 기간과 겹칩니다."));
	}

	@Test
	void 일정_조회는_날짜_구간을_넘기고_막힌_날짜를_돌려준다() throws Exception {
		LocalDate from = LocalDate.of(2026, 11, 11);
		LocalDate to = LocalDate.of(2026, 11, 30);
		when(rentalService.getAvailability(10L, from, to)).thenReturn(new RentalAvailabilityResponse(
				10L, from, to, true, true, 7,
				List.of(new RentalAvailabilityResponse.UnavailableDate(LocalDate.of(2026, 11, 20),
						UnavailableReason.RESERVED)),
				List.of(),
				List.of(new RentalAvailabilityResponse.PublicHolidayDate(LocalDate.of(2026, 11, 11), "테스트공휴일"))));

		mockMvc.perform(get("/api/v1/clothes/10/availability")
						.param("from", "2026-11-11").param("to", "2026-11-30"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.maxRentalDays").value(7))
				.andExpect(jsonPath("$.data.directUnavailableDates[0].date").value("2026-11-20"))
				.andExpect(jsonPath("$.data.directUnavailableDates[0].reason").value("RESERVED"));
	}

	@Test
	void 받은_신청_목록은_로그인한_주인과_필터를_넘긴다() throws Exception {
		loginAs(OWNER_ID);
		when(rentalService.getReceivedRequests(OWNER_ID, 10L, RentalStatus.REQUESTED)).thenReturn(List.of());

		mockMvc.perform(get("/api/v1/users/me/rental-requests").param("clothesId", "10").param("status", "REQUESTED"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").isArray());

		verify(rentalService).getReceivedRequests(OWNER_ID, 10L, RentalStatus.REQUESTED);
	}

	@Test
	void 수락하면_무효_처리된_신청_id를_함께_돌려준다() throws Exception {
		loginAs(OWNER_ID);
		when(rentalService.accept(OWNER_ID, 1L)).thenReturn(new RentalAcceptResult(1L, List.of(2L, 3L)));

		mockMvc.perform(patch("/api/v1/rentals/1/accept"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.rentalId").value(1))
				.andExpect(jsonPath("$.data.invalidatedRentalIds[1]").value(3));
	}

	@Test
	void 거절은_사유와_직접_입력을_넘긴다() throws Exception {
		loginAs(OWNER_ID);
		mockMvc.perform(patch("/api/v1/rentals/1/reject")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"reason":"ETC","reasonDetail":"일정이 바뀌었어요"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));

		verify(rentalService).reject(OWNER_ID, 1L, RejectReason.ETC, "일정이 바뀌었어요");
	}

	@Test
	void 거절_사유가_없으면_400() throws Exception {
		mockMvc.perform(patch("/api/v1/rentals/1/reject")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("거절 사유를 선택해 주세요."));
	}

	@Test
	void 수락_전_취소는_본문_없이_요청할_수_있다() throws Exception {
		mockMvc.perform(patch("/api/v1/rentals/1/cancel"))
				.andExpect(status().isOk());

		verify(rentalService).cancel(BORROWER_ID, 1L, null);
	}

	@Test
	void 수락_후_취소는_사유를_넘긴다() throws Exception {
		loginAs(OWNER_ID);
		mockMvc.perform(patch("/api/v1/rentals/1/cancel")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"reason":"사정이 생겼어요"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));

		verify(rentalService).cancel(OWNER_ID, 1L, "사정이 생겼어요");
	}

	@Test
	void 취소_사유가_255자를_넘으면_400() throws Exception {
		mockMvc.perform(patch("/api/v1/rentals/1/cancel")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reason\":\"" + "가".repeat(256) + "\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("취소 사유는 255자까지 입력할 수 있습니다."));
	}

	@Test
	void 전달_완료는_로그인한_주인으로_요청한다() throws Exception {
		loginAs(OWNER_ID);
		mockMvc.perform(patch("/api/v1/rentals/1/handover"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));

		verify(rentalService).handOver(OWNER_ID, 1L);
	}

	@Test
	void 수령과_반납은_로그인한_대여자로_요청한다() throws Exception {
		mockMvc.perform(patch("/api/v1/rentals/1/receipt")).andExpect(status().isOk());
		mockMvc.perform(patch("/api/v1/rentals/1/return")).andExpect(status().isOk());

		verify(rentalService).receive(BORROWER_ID, 1L);
		verify(rentalService).returnItem(BORROWER_ID, 1L);
	}

	@Test
	void 거래_완료는_로그인한_주인으로_요청한다() throws Exception {
		loginAs(OWNER_ID);
		mockMvc.perform(patch("/api/v1/rentals/1/complete")).andExpect(status().isOk());

		verify(rentalService).complete(OWNER_ID, 1L);
	}

	@Test
	void 단계를_건너뛰면_서비스의_상태_오류를_그대로_응답한다() throws Exception {
		loginAs(OWNER_ID);
		doThrow(new RentalException(RentalErrorCode.INVALID_RENTAL_STATUS))
				.when(rentalService).complete(OWNER_ID, 1L);

		mockMvc.perform(patch("/api/v1/rentals/1/complete"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RENTAL_409_4"));
	}

	@Test
	void 거래_상세는_조회자_역할과_다음_할_일을_준다() throws Exception {
		loginAs(OWNER_ID);
		when(rentalService.getDetail(OWNER_ID, 1L)).thenReturn(detail());

		mockMvc.perform(get("/api/v1/rentals/1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("ACCEPTED"))
				.andExpect(jsonPath("$.data.nextAction").value("HANDOVER"))
				.andExpect(jsonPath("$.data.nextActionBy").value("OWNER"))
				.andExpect(jsonPath("$.data.viewerRole").value("OWNER"));
	}

	@Test
	void 거래_상세는_로그인한_사용자를_조회자로_넘긴다() throws Exception {
		when(rentalService.getDetail(BORROWER_ID, 1L)).thenReturn(detail());

		mockMvc.perform(get("/api/v1/rentals/1")).andExpect(status().isOk());

		verify(rentalService).getDetail(BORROWER_ID, 1L);
	}

	@Test
	void 거래_상세는_상대_정보와_숨김_기한이_null이어도_필드를_포함한다() throws Exception {
		// 상대 번호와 사진, 숨김 기한이 모두 비어 있는 응답을 준비한다.
		loginAs(OWNER_ID);
		when(rentalService.getDetail(OWNER_ID, 1L)).thenReturn(detail());

		// 세 필드가 응답에 존재하고 JSON null로 표현되는지 확인한다.
		mockMvc.perform(get("/api/v1/rentals/1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.counterpartPhone").hasJsonPath())
				.andExpect(jsonPath("$.data.counterpartPhone").value(nullValue()))
				.andExpect(jsonPath("$.data.counterpartProfileImageUrl").hasJsonPath())
				.andExpect(jsonPath("$.data.counterpartProfileImageUrl").value(nullValue()))
				.andExpect(jsonPath("$.data.phoneHiddenAt").hasJsonPath())
				.andExpect(jsonPath("$.data.phoneHiddenAt").value(nullValue()));
	}

	@Test
	void 거래_상세는_상대_번호와_사진_URL과_숨김_기한을_그대로_준다() throws Exception {
		// 새 필드 세 개가 채워진 완료 거래 응답을 준비한다.
		RentalDetailResponse completed = new RentalDetailResponse(1L, RentalStatus.COMPLETED,
				RentalNextAction.NONE, null, ActorType.BORROWER, 10L, "하객룩 원피스", 1L, "주인", 2L, "대여자",
				"010-1234-5678", "/local-images/profiles/1.jpg",
				LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22), TradeMethod.DIRECT,
				15000, null, LaundryBy.BORROWER, LaundryMethod.DRY_CLEAN, null, null, null, null,
				LocalDateTime.of(2026, 11, 18, 10, 0), LocalDateTime.of(2026, 11, 20, 10, 0),
				LocalDateTime.of(2026, 11, 18, 12, 0), LocalDateTime.of(2026, 11, 20, 10, 0),
				LocalDateTime.of(2026, 11, 20, 11, 0), LocalDateTime.of(2026, 11, 22, 18, 0),
				LocalDateTime.of(2026, 11, 23, 18, 15, 42), LocalDateTime.of(2026, 11, 30, 18, 15, 42));
		when(rentalService.getDetail(BORROWER_ID, 1L)).thenReturn(completed);

		// 번호 표기와 URL 원문, 숨김 시각이 응답에 동일하게 담기는지 확인한다.
		mockMvc.perform(get("/api/v1/rentals/1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.counterpartPhone").value("010-1234-5678"))
				.andExpect(jsonPath("$.data.counterpartProfileImageUrl").value("/local-images/profiles/1.jpg"))
				.andExpect(jsonPath("$.data.phoneHiddenAt").value("2026-11-30T18:15:42"));
	}

	@Test
	void 거래_당사자가_아니면_상세_조회에_403을_반환한다() throws Exception {
		// 제3자로 로그인하고 서비스에서 거래 접근 거부 예외를 반환하도록 설정한다.
		long thirdPartyId = 303L;
		loginAs(thirdPartyId);
		when(rentalService.getDetail(thirdPartyId, 1L))
				.thenThrow(new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED));

		// 컨트롤러가 거래 권한 오류를 HTTP 403과 정해진 코드로 반환하는지 확인한다.
		mockMvc.perform(get("/api/v1/rentals/1"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("RENTAL_403_1"));
	}

	@Test
	void 체크포인트_사진은_로그인한_사용자와_단계_사진_목록을_넘긴다() throws Exception {
		loginAs(OWNER_ID);

		mockMvc.perform(post("/api/v1/rentals/1/checkpoints/HANDOVER/photos")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"photos":[{"imageId":55,"photoPart":"FRONT"},{"imageId":56,"photoPart":"BACK"},
								{"imageId":57,"photoPart":"LABEL"}]}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));

		verify(checkpointService).uploadPhotos(OWNER_ID, 1L, RentalPhotoStage.HANDOVER, List.of(
				new CheckpointPhotoUploadRequest.Photo(55L, PhotoPart.FRONT),
				new CheckpointPhotoUploadRequest.Photo(56L, PhotoPart.BACK),
				new CheckpointPhotoUploadRequest.Photo(57L, PhotoPart.LABEL)));
	}

	@Test
	void 체크포인트_사진이_비어_있으면_서비스까지_가지_않고_400() throws Exception {
		mockMvc.perform(post("/api/v1/rentals/1/checkpoints/RECEIVE/photos")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"photos\":[]}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("사진을 올려 주세요."));

		verifyNoInteractions(checkpointService);
	}

	@Test
	void 없는_단계_이름이면_400() throws Exception {
		mockMvc.perform(post("/api/v1/rentals/1/checkpoints/UNKNOWN/photos")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"photos\":[{\"imageId\":55,\"photoPart\":\"FRONT\"}]}"))
				.andExpect(status().isBadRequest());

		verifyNoInteractions(checkpointService);
	}

	@Test
	void 사진_비교는_로그인한_사용자로_4단계를_돌려준다() throws Exception {
		when(checkpointService.getCheckpoints(BORROWER_ID, 1L)).thenReturn(new RentalCheckpointResponse(1L, List.of(
				new RentalCheckpointResponse.Stage(RentalCheckpointResponse.Step.REGISTER, ActorType.OWNER,
						LocalDateTime.of(2026, 11, 1, 10, 12), null, List.of(new RentalCheckpointResponse.Photo(
								PhotoPart.FRONT, "https://img/front.jpg", LocalDateTime.of(2026, 11, 1, 10, 12)))),
				new RentalCheckpointResponse.Stage(RentalCheckpointResponse.Step.HANDOVER, ActorType.OWNER, null,
						null, List.of()))));

		mockMvc.perform(get("/api/v1/rentals/1/checkpoints"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.stages[0].step").value("REGISTER"))
				.andExpect(jsonPath("$.data.stages[0].photos[0].imageUrl").value("https://img/front.jpg"))
				.andExpect(jsonPath("$.data.stages[1].photos").isEmpty());
	}

	@Test
	void 내_거래_내역은_탭을_지정하지_않으면_두_탭을_함께_준다() throws Exception {
		MyRentalResponse card = new MyRentalResponse(55L, RentalStatus.ACCEPTED, 10L, "하객룩 원피스",
				"https://img/front.jpg", "마포구", LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22),
				TradeMethod.DIRECT, OWNER_ID, "주인", LocalDateTime.of(2026, 11, 18, 10, 0),
				LocalDateTime.of(2026, 11, 20, 10, 0));
		when(myRentalService.getMyRentals(BORROWER_ID, null, null, 20)).thenReturn(new MyRentalTabsResponse(
				new MyRentalListResponse(List.of(card), 55L, true),
				new MyRentalListResponse(List.of(), null, false)));

		mockMvc.perform(get("/api/v1/users/me/rentals"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.BORROWER.content[0].rentalId").value(55))
				.andExpect(jsonPath("$.data.BORROWER.content[0].regionName").value("마포구"))
				.andExpect(jsonPath("$.data.BORROWER.content[0].counterpartNickname").value("주인"))
				.andExpect(jsonPath("$.data.BORROWER.nextCursor").value(55))
				.andExpect(jsonPath("$.data.BORROWER.hasNext").value(true))
				.andExpect(jsonPath("$.data.OWNER.hasNext").value(false));
	}

	@Test
	void 빌려준_옷_탭은_로그인한_주인으로_조회하고_요청하지_않은_탭은_빠진다() throws Exception {
		loginAs(OWNER_ID);
		when(myRentalService.getMyRentals(OWNER_ID, MyRentalRole.OWNER, null, 20)).thenReturn(
				MyRentalTabsResponse.of(MyRentalRole.OWNER, new MyRentalListResponse(List.of(), null, false)));

		mockMvc.perform(get("/api/v1/users/me/rentals").param("role", "OWNER"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.OWNER.content").isEmpty())
				.andExpect(jsonPath("$.data.BORROWER").doesNotExist());

		verify(myRentalService).getMyRentals(OWNER_ID, MyRentalRole.OWNER, null, 20);
	}

	@Test
	void 내_거래_내역은_커서와_개수를_그대로_넘긴다() throws Exception {
		when(myRentalService.getMyRentals(BORROWER_ID, MyRentalRole.BORROWER, 123L, 5)).thenReturn(
				MyRentalTabsResponse.of(MyRentalRole.BORROWER, new MyRentalListResponse(List.of(), null, false)));

		mockMvc.perform(get("/api/v1/users/me/rentals")
						.param("role", "BORROWER").param("cursor", "123").param("size", "5"))
				.andExpect(status().isOk());

		verify(myRentalService).getMyRentals(BORROWER_ID, MyRentalRole.BORROWER, 123L, 5);
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"size, 0", "size, 51", "cursor, 0", "cursor, -1", "cursor, abc", "role, LENDER"})
	void 내_거래_내역_파라미터가_범위를_벗어나면_서비스까지_가지_않는다(String name, String value) throws Exception {
		mockMvc.perform(get("/api/v1/users/me/rentals").param(name, value))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		verifyNoInteractions(myRentalService);
	}

	private static RentalDetailResponse detail() {
		// 상대 번호와 사진 URL, 숨김 기한이 비어 있는 수락 건을 준비한다.
		return new RentalDetailResponse(1L, RentalStatus.ACCEPTED, RentalNextAction.HANDOVER, ActorType.OWNER,
				ActorType.OWNER, 10L, "하객룩 원피스", 1L, "주인", 2L, "대여자",
				null, null,
				LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22), TradeMethod.DIRECT,
				15000, null, LaundryBy.BORROWER, LaundryMethod.DRY_CLEAN,
				null, null, null, null,
				LocalDateTime.of(2026, 11, 11, 10, 0), LocalDateTime.of(2026, 11, 13, 10, 0),
				LocalDateTime.of(2026, 11, 11, 12, 0), null, null, null, null, null);
	}

}
