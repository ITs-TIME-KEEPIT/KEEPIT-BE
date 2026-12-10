package com.keepit.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.auth.controller.KakaoLoginController;
import com.keepit.auth.service.KakaoLoginService;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.config.SwaggerConfig;
import com.keepit.user.controller.ProfileRegistrationController;
import com.keepit.user.service.ProfileRegistrationService;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({KakaoLoginController.class, ProfileRegistrationController.class})
@AutoConfigureMockMvc(addFilters = false)
@Import({SwaggerConfig.class, SpringDocConfiguration.class, SpringDocConfigProperties.class,
		SpringDocWebMvcConfiguration.class})
class AuthApiDocsTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean KakaoLoginService login;
	@MockitoBean LoginTokenService loginTokens;
	@MockitoBean ProfileRegistrationService registration;

	@Test
	void swaggerSeparatesKakaoLoginFromUserProfileRegistration() throws Exception {
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.summary").value("카카오 모바일 로그인"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.requestBody").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.parameters").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.security.length()").value(1))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.security[0].kakaoBearerAuth").isArray())
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.type").value("http"))
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.scheme").value("bearer"))
				.andExpect(jsonPath("$.security[0].bearerAuth").isArray())
				// Authorize 창에서 입력할 토큰을 API별로 구분한다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.summary").value("KEEPIT JWT 토큰 재발급"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.description",
						Matchers.containsString("KEEPIT 백엔드가 발급한 JWT 리프레시 토큰")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.security.length()").value(1))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.security[0].keepitRefreshBearerAuth").isArray())
				.andExpect(jsonPath("$.components.securitySchemes.keepitRefreshBearerAuth.scheme").value("bearer"))
				// 재발급 성공 예시는 응답 스키마를 유지하면서 AUTHENTICATED만 보여 주고, 실제 응답처럼 signupToken은 생략한다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json'].schema['$ref']",
						Matchers.endsWith("SuccessResponseLoginResult")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json']"
						+ ".examples.AUTHENTICATED.value.data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json']"
						+ ".examples.AUTHENTICATED.value.data.signupToken").doesNotExist())
				// 실패 응답은 공통 에러 응답 스키마와 실제 에러 코드 예시를 보여 준다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['400'].content['application/json']"
						+ ".examples.AUTH_400_4.value.code").value("AUTH_400_4"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['401'].content['application/json']"
						+ ".examples.AUTH_401_3.value.code").value("AUTH_401_3"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['403'].content['application/json']"
						+ ".examples.AUTH_403_1.value.success").value(false))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['403'].content['application/json'].schema['$ref']",
						Matchers.endsWith("ErrorResponse")))
				// 정해진 값만 오는 status는 값별 의미를 설명에 적는다.
				.andExpect(jsonPath("$.components.schemas.LoginResult.properties.status.description",
						Matchers.allOf(Matchers.containsString("PROFILE_REQUIRED"), Matchers.containsString("AUTHENTICATED"))))
				.andExpect(jsonPath("$.components.securitySchemes.bearerAuth.description",
						Matchers.containsString("백엔드가 발급한 KEEPIT JWT")))
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.description",
						Matchers.containsString("POST /api/v1/auth/kakao/login 하나에만")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].get").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/callback']").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/profile']").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.summary").value("회원 프로필 등록"))
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.tags[0]").value("Users"))
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.requestBody.content['multipart/form-data']").exists());
	}
}
