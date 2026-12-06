package com.keepit.clothing.controller;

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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 대여 중지·재개 API가 보안 필터 뒤에 있는지 확인한다.
 * ClothingControllerTest는 보안 필터가 없는 standalone 설정이라, 토큰 없는 요청은 실제 필터 체인으로 따로 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ClothingRentalStatusSecurityTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	@DisplayName("토큰 없이 대여 상태를 바꾸려 하면 401 GLOBAL_401")
	void 인증_없음() throws Exception {
		mockMvc.perform(patch("/api/v1/clothes/1/rental-status")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\": \"PAUSED\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

}
