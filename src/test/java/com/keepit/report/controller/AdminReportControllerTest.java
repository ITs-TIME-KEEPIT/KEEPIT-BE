package com.keepit.report.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.global.exception.GlobalExceptionHandler;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.report.dto.AdminReportResponse;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.report.service.AdminReportService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 운영자 신고 처리 API의 요청·응답 모양. 권한 확인은 보안 필터가 맡으므로
 * 여기서는 보지 않는다(AdminReportSecurityTest).
 */
class AdminReportControllerTest {

	private final AdminReportService adminReportService = mock(AdminReportService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.standaloneSetup(new AdminReportController(adminReportService))
				.setControllerAdvice(new GlobalExceptionHandler())
				.build();
	}

	@Test
	void 상태를_주지_않으면_전체를_조회한다() throws Exception {
		when(adminReportService.getReports(isNull())).thenReturn(List.of(응답(ReportStatus.RECEIVED)));

		mockMvc.perform(get("/api/v1/admin/reports"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].reportId").value(7))
				.andExpect(jsonPath("$.data[0].status").value("RECEIVED"));

		verify(adminReportService).getReports(null);
	}

	@Test
	void 상태를_주면_그_상태만_거른다() throws Exception {
		when(adminReportService.getReports(ReportStatus.RECEIVED))
				.thenReturn(List.of(응답(ReportStatus.RECEIVED)));

		mockMvc.perform(get("/api/v1/admin/reports").param("status", "RECEIVED"))
				.andExpect(status().isOk());

		verify(adminReportService).getReports(ReportStatus.RECEIVED);
	}

	@Test
	void 종결하면_바뀐_신고를_돌려준다() throws Exception {
		when(adminReportService.updateStatus(eq(7L), eq(ReportStatus.RESOLVED), any()))
				.thenReturn(응답(ReportStatus.RESOLVED));

		mockMvc.perform(patch("/api/v1/admin/reports/7")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status": "RESOLVED", "adminNote": "세탁비 정산 안내함"}"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("RESOLVED"));

		verify(adminReportService).updateStatus(7L, ReportStatus.RESOLVED, "세탁비 정산 안내함");
	}

	/** 메모는 선택이라 본문에 없어도 통과해야 한다. */
	@Test
	void 메모_없이도_상태를_바꿀_수_있다() throws Exception {
		when(adminReportService.updateStatus(eq(7L), eq(ReportStatus.REVIEWING), isNull()))
				.thenReturn(응답(ReportStatus.REVIEWING));

		mockMvc.perform(patch("/api/v1/admin/reports/7")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status": "REVIEWING"}"""))
				.andExpect(status().isOk());

		verify(adminReportService).updateStatus(7L, ReportStatus.REVIEWING, null);
	}

	@Test
	void 옮길_상태를_빠뜨리면_400이고_서비스를_부르지_않는다() throws Exception {
		mockMvc.perform(patch("/api/v1/admin/reports/7")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isBadRequest());

		verifyNoInteractions(adminReportService);
	}

	@Test
	void 이미_종결된_신고를_다시_옮기면_409() throws Exception {
		doThrow(new ReportException(ReportErrorCode.REPORT_STATUS_NOT_CHANGEABLE))
				.when(adminReportService).updateStatus(any(), any(), any());

		mockMvc.perform(patch("/api/v1/admin/reports/7")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status": "REVIEWING"}"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REPORT_409_2"));
	}

	@Test
	void 없는_신고를_처리하려_하면_404() throws Exception {
		doThrow(new ReportException(ReportErrorCode.REPORT_NOT_FOUND))
				.when(adminReportService).updateStatus(any(), any(), any());

		mockMvc.perform(patch("/api/v1/admin/reports/999")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status": "RESOLVED"}"""))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("REPORT_404_1"));
	}

	private AdminReportResponse 응답(ReportStatus status) {
		return new AdminReportResponse(7L, status, ReportType.DAMAGE_UNWEARABLE, "소매가 찢어졌어요",
				55L, RentalStatus.RETURNED, 1L, "선우", 1L, "선우", 2L, "지연",
				LocalDateTime.of(2026, 12, 25, 10, 0),
				status == ReportStatus.RESOLVED ? LocalDateTime.of(2026, 12, 26, 15, 0) : null,
				status == ReportStatus.RESOLVED ? "세탁비 정산 안내함" : null);
	}

}
