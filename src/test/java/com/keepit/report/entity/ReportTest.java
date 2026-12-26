package com.keepit.report.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * 신고 엔티티가 처리 상태를 스스로 판단해 옮기는지 확인한다.
 */
class ReportTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 26, 15, 0);

	private Report 접수된_신고() {
		return Report.builder().type(ReportType.DELAY).content("반납이 늦어요").build();
	}

	@Test
	void 종결하면_종결_시각과_메모가_남는다() {
		Report report = 접수된_신고();

		report.moveTo(ReportStatus.RESOLVED, "양쪽 확인 후 안내함", NOW);

		assertThat(report.getStatus()).isEqualTo(ReportStatus.RESOLVED);
		assertThat(report.getResolvedAt()).isEqualTo(NOW);
		assertThat(report.getAdminNote()).isEqualTo("양쪽 확인 후 안내함");
	}

	@Test
	void 검토_중으로_옮길_때는_종결_시각을_남기지_않는다() {
		Report report = 접수된_신고();

		report.moveTo(ReportStatus.REVIEWING, null, NOW);

		assertThat(report.getStatus()).isEqualTo(ReportStatus.REVIEWING);
		assertThat(report.getResolvedAt()).isNull();
	}

	/** 메모 없이 종결하는 요청이 검토 단계에서 적어 둔 메모를 지우면 안 된다. */
	@Test
	void 메모를_보내지_않으면_앞서_적은_메모를_그대로_둔다() {
		Report report = 접수된_신고();
		report.moveTo(ReportStatus.REVIEWING, "사진 확인 중", NOW);

		report.moveTo(ReportStatus.RESOLVED, "   ", NOW.plusHours(1));

		assertThat(report.getAdminNote()).isEqualTo("사진 확인 중");
	}

	@Test
	void 이미_종결된_신고는_다시_옮길_수_없다() {
		Report report = 접수된_신고();
		report.moveTo(ReportStatus.RESOLVED, null, NOW);

		assertThatThrownBy(() -> report.moveTo(ReportStatus.REVIEWING, null, NOW))
				.isInstanceOf(ReportException.class)
				.extracting("responseCode")
				.isEqualTo(ReportErrorCode.REPORT_STATUS_NOT_CHANGEABLE);
	}

	@Test
	void 옮길_상태를_주지_않으면_거절한다() {
		Report report = 접수된_신고();

		assertThatThrownBy(() -> report.moveTo(null, null, NOW))
				.isInstanceOf(ReportException.class)
				.extracting("responseCode")
				.isEqualTo(ReportErrorCode.REPORT_STATUS_NOT_CHANGEABLE);
	}

}
