package com.keepit.report.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 운영자 API가 ADMIN 권한 뒤에 있는지 확인한다.
 *
 * <p>종결은 거래 양쪽의 탈퇴 차단을 푸는 일이라, 일반 회원이 부를 수 있으면 안 된다.
 * AdminReportControllerTest는 보안 필터가 없는 standalone 설정이라 여기서 따로 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class AdminReportSecurityTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	@DisplayName("토큰 없이 신고 목록을 보려 하면 401")
	void 인증_없음() throws Exception {
		mockMvc.perform(get("/api/v1/admin/reports"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

	@Test
	@DisplayName("일반 회원이 신고 목록을 보려 하면 403")
	@WithMockUser(roles = "USER")
	void 일반_회원_조회() throws Exception {
		mockMvc.perform(get("/api/v1/admin/reports"))
				.andExpect(status().isForbidden());
	}

	@Test
	@DisplayName("일반 회원이 신고를 종결하려 하면 403")
	@WithMockUser(roles = "USER")
	void 일반_회원_종결() throws Exception {
		mockMvc.perform(patch("/api/v1/admin/reports/1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status": "RESOLVED"}"""))
				.andExpect(status().isForbidden());
	}

}
