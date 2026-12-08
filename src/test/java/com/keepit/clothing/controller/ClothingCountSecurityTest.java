package com.keepit.clothing.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 옷 목록 결과 개수 API가 목록과 같이 보안 필터 뒤에 있는지(로그인한 회원만 조회) 확인한다.
 * ClothingControllerTest는 보안 필터가 없는 standalone 설정이라, 토큰 없는 요청은 실제 필터 체인으로 따로 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ClothingCountSecurityTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	@DisplayName("토큰 없이 옷 목록 결과 개수를 조회하면 401 GLOBAL_401")
	void 인증_없음() throws Exception {
		mockMvc.perform(get("/api/v1/clothes/count").param("keyword", "셔츠"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

}
