package com.keepit.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.service.NotificationService;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.report.dto.AdminReportResponse;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.report.repository.ReportRepository;
import com.keepit.user.entity.User;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 운영자의 신고 처리 (ADM-620).
 */
@ExtendWith(MockitoExtension.class)
class AdminReportServiceTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 26, 15, 0);
	private static final Long REPORT_ID = 7L;

	@Mock
	private ReportRepository reportRepository;
	@Mock
	private NotificationService notificationService;

	private AdminReportService adminReportService;

	@BeforeEach
	void setUp() {
		Clock clock = Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
		adminReportService = new AdminReportService(reportRepository, notificationService, clock);
	}

	@Test
	void 상태를_주지_않으면_전체_목록을_준다() {
		when(reportRepository.findAllForAdmin(isNull())).thenReturn(List.of(신고()));

		List<AdminReportResponse> responses = adminReportService.getReports(null);

		assertThat(responses).hasSize(1);
		assertThat(responses.get(0).reportId()).isEqualTo(REPORT_ID);
		assertThat(responses.get(0).status()).isEqualTo(ReportStatus.RECEIVED);
	}

	@Test
	void 목록에_거래와_양쪽_회원이_함께_담긴다() {
		when(reportRepository.findAllForAdmin(ReportStatus.RECEIVED)).thenReturn(List.of(신고()));

		AdminReportResponse response = adminReportService.getReports(ReportStatus.RECEIVED).get(0);

		assertThat(response.rentalId()).isEqualTo(55L);
		assertThat(response.rentalStatus()).isEqualTo(RentalStatus.RETURNED);
		assertThat(response.ownerId()).isEqualTo(1L);
		assertThat(response.borrowerId()).isEqualTo(2L);
		assertThat(response.reporterId()).isEqualTo(1L);
	}

	/** 종결하는 순간 거래 양쪽의 탈퇴 차단이 풀리므로, 시각이 정확히 남아야 한다. */
	@Test
	void 종결하면_종결_시각이_남는다() {
		Report report = 신고();
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(report));

		AdminReportResponse response = adminReportService.updateStatus(
				REPORT_ID, ReportStatus.RESOLVED, "세탁비 정산 안내함");

		assertThat(response.status()).isEqualTo(ReportStatus.RESOLVED);
		assertThat(response.resolvedAt()).isEqualTo(NOW);
		assertThat(response.adminNote()).isEqualTo("세탁비 정산 안내함");
	}

	/** 운영자 둘이 같은 신고를 동시에 처리할 수 있어 행을 잠그고 읽어야 한다. */
	@Test
	void 상태를_바꿀_때는_신고_행을_잠그고_읽는다() {
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(신고()));

		adminReportService.updateStatus(REPORT_ID, ReportStatus.REVIEWING, null);

		verify(reportRepository).findByIdForUpdate(REPORT_ID);
	}

	@Test
	void 없는_신고를_처리하려_하면_404() {
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> adminReportService.updateStatus(REPORT_ID, ReportStatus.RESOLVED, null))
				.isInstanceOf(ReportException.class)
				.extracting("responseCode")
				.isEqualTo(ReportErrorCode.REPORT_NOT_FOUND);
	}

	@Test
	void 이미_종결된_신고를_다시_옮기려_하면_409() {
		Report report = 신고();
		report.moveTo(ReportStatus.RESOLVED, null, NOW);
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(report));

		assertThatThrownBy(() -> adminReportService.updateStatus(REPORT_ID, ReportStatus.REVIEWING, null))
				.isInstanceOf(ReportException.class)
				.extracting("responseCode")
				.isEqualTo(ReportErrorCode.REPORT_STATUS_NOT_CHANGEABLE);
	}

	/** 신고한 쪽도 상대도 결과를 알아야 하므로 양쪽에 알린다. */
	@Test
	void 종결하면_거래_양쪽에_알린다() {
		Report report = 신고();
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(report));

		adminReportService.updateStatus(REPORT_ID, ReportStatus.RESOLVED, null);

		Rental rental = report.getRental();
		verify(notificationService).notifyRental(rental.getOwner(), rental,
				NotificationType.ADMIN_STATUS_CHANGED);
		verify(notificationService).notifyRental(rental.getBorrower(), rental,
				NotificationType.ADMIN_STATUS_CHANGED);
	}

	/** 검토 중은 운영자가 보기 시작했다는 표시일 뿐이라 알릴 내용이 없다. */
	@Test
	void 검토_중으로만_옮기면_알리지_않는다() {
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(신고()));

		adminReportService.updateStatus(REPORT_ID, ReportStatus.REVIEWING, null);

		verifyNoInteractions(notificationService);
	}

	@Test
	void 전이가_거절되면_알리지_않는다() {
		Report report = 신고();
		report.moveTo(ReportStatus.RESOLVED, null, NOW);
		when(reportRepository.findByIdForUpdate(REPORT_ID)).thenReturn(Optional.of(report));

		assertThatThrownBy(() -> adminReportService.updateStatus(REPORT_ID, ReportStatus.RESOLVED, null))
				.isInstanceOf(ReportException.class);

		verifyNoInteractions(notificationService);
	}

	private Report 신고() {
		User owner = 회원(1L, "선우");
		User borrower = 회원(2L, "지연");

		Clothing clothing = Clothing.builder()
				.owner(owner).title("하객룩 원피스").rentalFee(15000)
				.deliveryAvailable(true).deliveryFee(3500)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
		ReflectionTestUtils.setField(clothing, "id", 10L);

		RentalPeriod period = new RentalPeriod(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23));
		Rental rental = Rental.request(clothing, borrower, period, TradeMethod.DIRECT, NOW.minusDays(5));
		ReflectionTestUtils.setField(rental, "id", 55L);
		ReflectionTestUtils.setField(rental, "status", RentalStatus.RETURNED);

		Report report = Report.builder()
				.rental(rental)
				.reporter(owner)
				.type(ReportType.DAMAGE_UNWEARABLE)
				.content("소매가 찢어졌어요")
				.build();
		ReflectionTestUtils.setField(report, "id", REPORT_ID);
		ReflectionTestUtils.setField(report, "createdAt", NOW.minusDays(1));
		return report;
	}

	private User 회원(Long id, String nickname) {
		User user = User.builder().kakaoId("kakao-" + id).nickname(nickname).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
