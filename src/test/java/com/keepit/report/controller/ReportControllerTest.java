package com.keepit.report.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.global.exception.GlobalExceptionHandler;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.report.dto.ReportIdResponse;
import com.keepit.report.entity.ReportType;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.report.service.ReportService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ReportControllerTest {

	private static final Long LOGIN_USER_ID = 202L;

	private final ReportService reportService = mock(ReportService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.standaloneSetup(new ReportController(reportService))
				.setControllerAdvice(new GlobalExceptionHandler())
				// @AuthenticationPrincipal을 풀 수 있게 해석기를 등록한다
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(LOGIN_USER_ID, null, List.of()));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void 신고가_접수되면_201과_신고_id를_돌려준다() throws Exception {
		when(reportService.report(any(), any(), any(), any())).thenReturn(new ReportIdResponse(7L));

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"DAMAGE_UNWEARABLE","content":"소매 안쪽이 찢어져 있어요"}
								"""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_201"))
				.andExpect(jsonPath("$.data.reportId").value(7));

		// 로그인한 사용자가 신고자로 넘어간다.
		verify(reportService).report(LOGIN_USER_ID, 55L, ReportType.DAMAGE_UNWEARABLE, "소매 안쪽이 찢어져 있어요");
	}

	@Test
	void 상세_내용은_빼고_보낼_수_있다() throws Exception {
		when(reportService.report(any(), any(), any(), any())).thenReturn(new ReportIdResponse(8L));

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"DELAY"}
								"""))
				.andExpect(status().isCreated());

		verify(reportService).report(LOGIN_USER_ID, 55L, ReportType.DELAY, null);
	}

	@Test
	void 유형이_없으면_서비스까지_가지_않고_400() throws Exception {
		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"content":"무슨 일이 있었어요"}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("신고 유형을 선택해 주세요."));

		verifyNoInteractions(reportService);
	}

	@Test
	void 없는_유형을_보내면_400() throws Exception {
		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"SOMETHING_ELSE"}
								"""))
				.andExpect(status().isBadRequest());

		verifyNoInteractions(reportService);
	}

	@Test
	void 상세_내용이_1000자를_넘으면_400() throws Exception {
		String tooLong = "가".repeat(1001);

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"type\":\"ETC\",\"content\":\"" + tooLong + "\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("상세 내용은 1000자까지 입력할 수 있습니다."));

		verifyNoInteractions(reportService);
	}

	@Test
	void 당사자가_아니면_403() throws Exception {
		doThrow(new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED))
				.when(reportService).report(any(), eq(55L), any(), any());

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"DELAY"}
								"""))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("RENTAL_403_1"));
	}

	@Test
	void 없는_거래면_404() throws Exception {
		doThrow(new RentalException(RentalErrorCode.RENTAL_NOT_FOUND))
				.when(reportService).report(any(), eq(999L), any(), any());

		mockMvc.perform(post("/api/v1/rentals/999/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"DELAY"}
								"""))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("RENTAL_404_1"));
	}

	@Test
	void 신고할_수_없는_상태면_409() throws Exception {
		doThrow(new ReportException(ReportErrorCode.REPORT_STATUS_NOT_REPORTABLE))
				.when(reportService).report(any(), eq(55L), any(), any());

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"DELAY"}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REPORT_409_1"));
	}

	@Test
	void 기타인데_상세_내용이_없으면_서비스_규칙으로_400() throws Exception {
		doThrow(new ReportException(ReportErrorCode.REPORT_CONTENT_REQUIRED))
				.when(reportService).report(any(), eq(55L), any(), any());

		mockMvc.perform(post("/api/v1/rentals/55/reports")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"type":"ETC"}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("REPORT_400_1"))
				.andExpect(jsonPath("$.message").value("기타를 선택하면 어떤 문제인지 적어 주세요."));
	}

}
