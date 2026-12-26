package com.keepit.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.response.code.BaseResponseCode;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.report.dto.ReportIdResponse;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.repository.ReportRepository;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReportServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 20, 10, 0);
	private static final Long RENTAL_ID = 55L;
	private static final Long CLOTHING_ID = 10L;
	private static final Long REPORT_ID = 7L;
	private static final Long OWNER_ID = 1L;
	private static final Long BORROWER_ID = 2L;
	private static final Long STRANGER_ID = 3L;

	@Mock
	private ReportRepository reportRepository;
	@Mock
	private RentalRepository rentalRepository;
	@Mock
	private RentalSupportRepository supportRepository;

	private ReportService reportService;
	private User owner;
	private User borrower;
	private Clothing clothing;
	private Rental rental;

	@BeforeEach
	void setUp() {
		reportService = new ReportService(reportRepository, rentalRepository, supportRepository);
		owner = user(OWNER_ID);
		borrower = user(BORROWER_ID);
		rental = rental(RentalStatus.RECEIVED);

		when(rentalRepository.findById(RENTAL_ID)).thenReturn(Optional.of(rental));
		// 거래를 읽기 전에 옷 행을 잠그는 평소 경로를 흉내 낸다.
		when(rentalRepository.findClothingIdById(RENTAL_ID)).thenReturn(Optional.of(CLOTHING_ID));
		when(supportRepository.findClothingForUpdate(CLOTHING_ID)).thenReturn(Optional.of(clothing));
		// 두 참여자 모두 탈퇴하지 않은 평소 상황을 기본값으로 둔다.
		givenParticipantStatuses(UserStatus.ACTIVE, UserStatus.ACTIVE);
		// 저장된 신고에 id가 붙어 돌아오는 상황을 흉내 낸다.
		when(reportRepository.save(any(Report.class))).thenAnswer(invocation -> {
			Report saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", REPORT_ID);
			return saved;
		});
	}

	@Test
	void 옷_주인이_상세_내용과_함께_신고하면_접수된다() {
		ReportIdResponse response = reportService.report(
				OWNER_ID, RENTAL_ID, ReportType.DAMAGE_UNWEARABLE, "소매 안쪽이 찢어져 있어요");

		assertThat(response.reportId()).isEqualTo(REPORT_ID);
		Report saved = captureSaved();
		assertThat(saved.getRental()).isSameAs(rental);
		assertThat(saved.getReporter()).isSameAs(owner);
		assertThat(saved.getType()).isEqualTo(ReportType.DAMAGE_UNWEARABLE);
		assertThat(saved.getContent()).isEqualTo("소매 안쪽이 찢어져 있어요");
		// 운영자가 아직 보지 않은 접수 상태로 시작한다.
		assertThat(saved.getStatus()).isEqualTo(ReportStatus.RECEIVED);
	}

	@Test
	void 대여자도_신고할_수_있고_신고자로_기록된다() {
		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DELAY, null);

		assertThat(captureSaved().getReporter()).isSameAs(borrower);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   ", "\n\t"})
	void 상세_내용이_없거나_공백뿐이면_입력하지_않은_것으로_본다(String content) {
		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.NO_SHOW, content);

		assertThat(captureSaved().getContent()).isNull();
	}

	@Test
	void 상세_내용의_앞뒤_공백은_지우고_저장한다() {
		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DAMAGE_WASHABLE, "  커피를 쏟았어요  ");

		assertThat(captureSaved().getContent()).isEqualTo("커피를 쏟았어요");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	void 기타를_골랐는데_상세_내용이_없으면_접수하지_않는다(String content) {
		assertError(() -> reportService.report(OWNER_ID, RENTAL_ID, ReportType.ETC, content),
				ReportErrorCode.REPORT_CONTENT_REQUIRED);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 기타라도_상세_내용이_있으면_접수한다() {
		reportService.report(OWNER_ID, RENTAL_ID, ReportType.ETC, "약속 장소에 다른 사람이 나왔어요");

		assertThat(captureSaved().getType()).isEqualTo(ReportType.ETC);
	}

	@Test
	void 거래_당사자가_아니면_신고할_수_없다() {
		assertError(() -> reportService.report(STRANGER_ID, RENTAL_ID, ReportType.DELAY, null),
				RentalErrorCode.RENTAL_ACCESS_DENIED);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 없는_거래는_신고할_수_없다() {
		when(rentalRepository.findClothingIdById(999L)).thenReturn(Optional.empty());

		assertError(() -> reportService.report(OWNER_ID, 999L, ReportType.DELAY, null),
				RentalErrorCode.RENTAL_NOT_FOUND);
		verify(reportRepository, never()).save(any());
	}

	@ParameterizedTest
	@EnumSource(value = RentalStatus.class,
			names = {"ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED", "COMPLETED"})
	void 옷을_주고받기로_한_뒤부터_완료까지는_신고할_수_있다(RentalStatus status) {
		rental = rental(status);
		when(rentalRepository.findById(RENTAL_ID)).thenReturn(Optional.of(rental));

		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DAMAGE_REPAIRABLE, null);

		assertThat(captureSaved().getRental()).isSameAs(rental);
	}

	@ParameterizedTest
	@EnumSource(value = RentalStatus.class,
			names = {"REQUESTED", "REJECTED", "CANCELED", "EXPIRED", "INVALIDATED"})
	void 성사되지_않은_거래는_신고할_수_없다(RentalStatus status) {
		rental = rental(status);
		when(rentalRepository.findById(RENTAL_ID)).thenReturn(Optional.of(rental));

		assertError(() -> reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DELAY, null),
				ReportErrorCode.REPORT_STATUS_NOT_REPORTABLE);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 신고해도_거래_상태는_바뀌지_않는다() {
		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DAMAGE_UNWEARABLE, "찢어졌어요");

		assertThat(rental.getStatus()).isEqualTo(RentalStatus.RECEIVED);
	}

	@Test
	void 같은_거래에_여러_번_신고할_수_있다() {
		reportService.report(BORROWER_ID, RENTAL_ID, ReportType.DAMAGE_WASHABLE, null);
		reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null);

		verify(reportRepository, org.mockito.Mockito.times(2)).save(any(Report.class));
	}

	// 신고자 본인이 정지면 JwtAuthenticationFilter에서 막혀 서비스까지 오지 않는다. 여기서 바꾸는 건 상대 상태다.
	@ParameterizedTest
	@EnumSource(value = UserStatus.class, names = {"ACTIVE", "SUSPENDED"})
	void 상대가_정지_상태여도_접수된다(UserStatus counterpartStatus) {
		givenParticipantStatuses(UserStatus.ACTIVE, counterpartStatus);

		reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null);

		assertThat(captureSaved().getRental()).isSameAs(rental);
	}

	@Test
	void 상대가_먼저_탈퇴했으면_접수하지_않는다() {
		givenParticipantStatuses(UserStatus.ACTIVE, UserStatus.DELETED);

		assertError(() -> reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null),
				RentalErrorCode.RENTAL_PARTICIPANT_DELETED);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 참여자_행이_없으면_접수하지_않는다() {
		when(supportRepository.lockUserStatuses(any())).thenReturn(new LinkedHashMap<>());

		assertError(() -> reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null),
				RentalErrorCode.USER_NOT_FOUND);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 잠금은_옷_거래_읽기_회원_저장_순서로_건다() {
		reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null);

		// 옷을 먼저 잠가야 상태를 확인한 뒤 취소가 끼어들지 못하고, 회원을 잠가야 탈퇴와 엇갈리지 않는다.
		// 거래를 바꾸는 다른 API와 잠금 순서(옷 → 회원)가 같아야 교착도 생기지 않는다.
		InOrder order = inOrder(supportRepository, rentalRepository, reportRepository);
		order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
		order.verify(rentalRepository).findById(RENTAL_ID);
		order.verify(supportRepository).lockUserStatuses(List.of(OWNER_ID, BORROWER_ID));
		order.verify(reportRepository).save(any(Report.class));
	}

	@Test
	void 옷을_찾지_못하면_신고할_수_없다() {
		when(supportRepository.findClothingForUpdate(CLOTHING_ID)).thenReturn(Optional.empty());

		assertError(() -> reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null),
				RentalErrorCode.CLOTHING_NOT_FOUND);
		verify(reportRepository, never()).save(any());
	}

	@Test
	void 옷을_잠근_뒤_취소된_거래가_보이면_접수하지_않는다() {
		// 옷 잠금을 기다리는 사이 취소가 커밋되면, 잠금 뒤 다시 읽은 거래는 CANCELED다.
		Rental canceled = rental(RentalStatus.CANCELED);
		when(rentalRepository.findById(RENTAL_ID)).thenReturn(Optional.of(canceled));

		assertError(() -> reportService.report(OWNER_ID, RENTAL_ID, ReportType.DELAY, null),
				ReportErrorCode.REPORT_STATUS_NOT_REPORTABLE);
		verify(reportRepository, never()).save(any());
	}

	private void givenParticipantStatuses(UserStatus ownerStatus, UserStatus borrowerStatus) {
		Map<Long, UserStatus> statuses = new LinkedHashMap<>();
		statuses.put(OWNER_ID, ownerStatus);
		statuses.put(BORROWER_ID, borrowerStatus);
		when(supportRepository.lockUserStatuses(any())).thenReturn(statuses);
	}

	private Report captureSaved() {
		ArgumentCaptor<Report> captor = ArgumentCaptor.forClass(Report.class);
		verify(reportRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
		return captor.getValue();
	}

	private static void assertError(Runnable action, BaseResponseCode expected) {
		assertThatThrownBy(action::run).extracting("responseCode").isEqualTo(expected);
	}

	private Rental rental(RentalStatus status) {
		clothing = Clothing.builder()
				.owner(owner).title("하객룩 원피스").rentalFee(15000)
				.deliveryAvailable(true).deliveryFee(3500)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
		ReflectionTestUtils.setField(clothing, "id", CLOTHING_ID);
		RentalPeriod period = new RentalPeriod(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23));
		Rental created = Rental.request(clothing, borrower, period, TradeMethod.DIRECT, NOW);
		ReflectionTestUtils.setField(created, "id", RENTAL_ID);
		ReflectionTestUtils.setField(created, "status", status);
		return created;
	}

	private static User user(Long id) {
		User user = User.builder().kakaoId("kakao-" + id).nickname("회원" + id).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
