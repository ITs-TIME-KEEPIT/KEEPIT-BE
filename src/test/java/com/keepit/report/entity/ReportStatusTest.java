package com.keepit.report.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 신고 처리 상태 전이 규칙. 접수 → 검토 중 → 종결 한 방향으로만 간다.
 */
class ReportStatusTest {

	@Test
	void 접수된_신고는_검토_중이나_종결로_갈_수_있다() {
		assertThat(ReportStatus.RECEIVED.canMoveTo(ReportStatus.REVIEWING)).isTrue();
		assertThat(ReportStatus.RECEIVED.canMoveTo(ReportStatus.RESOLVED)).isTrue();
	}

	@Test
	void 검토_중인_신고는_종결로만_갈_수_있다() {
		assertThat(ReportStatus.REVIEWING.canMoveTo(ReportStatus.RESOLVED)).isTrue();
		assertThat(ReportStatus.REVIEWING.canMoveTo(ReportStatus.RECEIVED)).isFalse();
	}

	/** 종결과 함께 탈퇴 차단이 풀리므로, 되돌리면 이미 탈퇴한 회원의 신고가 다시 처리 중이 된다. */
	@ParameterizedTest
	@EnumSource(ReportStatus.class)
	void 종결된_신고는_어디로도_옮길_수_없다(ReportStatus next) {
		assertThat(ReportStatus.RESOLVED.canMoveTo(next)).isFalse();
	}

	@ParameterizedTest
	@EnumSource(ReportStatus.class)
	void 같은_상태로는_옮길_수_없다(ReportStatus status) {
		assertThat(status.canMoveTo(status)).isFalse();
	}

}
