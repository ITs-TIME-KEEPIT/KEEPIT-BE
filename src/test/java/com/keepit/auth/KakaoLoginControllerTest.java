package com.keepit.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.auth.controller.KakaoLoginController;
import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.service.KakaoLoginService;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.exception.GlobalExceptionHandler;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoProperties;
import com.keepit.global.oauth.kakao.dto.KakaoTokenInfo;
import com.keepit.global.security.jwt.JwtProperties;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.notification.repository.PushDeviceRepository;
import com.keepit.user.entity.RefreshToken;
import com.keepit.user.entity.User;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class KakaoLoginControllerTest {

	private static final String REFRESH = "/api/v1/auth/kakao/refresh";
	private final JwtTokenProvider jwt = new JwtTokenProvider(
			new JwtProperties("test-secret-key-must-be-at-least-32-bytes-long!!", 60_000L, 120_000L));
	private final JsonMapper json = JsonMapper.builder().build();
	private KakaoOAuthClient kakao;
	private KakaoMemberService members;
	private UserRepository users;
	private RefreshTokenRepository sessions;
	private LoginTokenService loginTokens;
	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		kakao = mock(KakaoOAuthClient.class);
		members = mock(KakaoMemberService.class);
		users = mock(UserRepository.class);
		sessions = mock(RefreshTokenRepository.class);
		loginTokens = new LoginTokenService(jwt, sessions, users, mock(PushDeviceRepository.class),
				Clock.system(ClockConfig.SEOUL));
		var loginService = new KakaoLoginService(kakao, new KakaoProperties(12345L, "test-admin-key"), members, json);
		mvc = MockMvcBuilders.standaloneSetup(new KakaoLoginController(loginService, loginTokens))
				.setControllerAdvice(new GlobalExceptionHandler())
				.build();
	}

	@ParameterizedTest
	@ValueSource(strings = {"Bearer sdk-token", "bearer  sdk-token", "sdk-token"})
	void logsInWithKakaoTokenInAuthorizationHeader(String authorization) throws Exception {
		when(kakao.getTokenInfo("sdk-token")).thenReturn(new KakaoTokenInfo(42L, 12345L, 3600L));
		when(members.login("42")).thenReturn(LoginResult.profileRequired("signup-token"));

		mvc.perform(post("/api/v1/auth/kakao/login")
				.header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
				.andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"))
				.andExpect(jsonPath("$.data.signupToken").value("signup-token"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"Bearer expired-token", "expired-token"})
	void rejectsAnExpiredKakaoToken(String authorization) throws Exception {
		when(kakao.getTokenInfo("expired-token")).thenReturn(new KakaoTokenInfo(42L, 12345L, 0L));

		mvc.perform(post("/api/v1/auth/kakao/login")
				.header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("AUTH_401_1"));

		verifyNoInteractions(members);
	}

	@Test
	void requiresAnAuthorizationHeader() throws Exception {
		mvc.perform(post("/api/v1/auth/kakao/login"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AUTH_400_1"));

		verifyNoInteractions(kakao, members);
	}

	@ParameterizedTest
	@ValueSource(strings = {"Basic sdk-token", "Bearer", "Bearer ", "Bearer sdk token", "Bearer sdk-token,other",
			"sdk token", "sdk-token,other"})
	void rejectsMalformedAuthorizationHeaders(String authorization) throws Exception {
		mvc.perform(post("/api/v1/auth/kakao/login")
				.header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AUTH_400_1"));

		verifyNoInteractions(kakao, members);
	}

	@Test
	void doesNotAcceptKakaoTokenFromJsonBody() throws Exception {
		mvc.perform(post("/api/v1/auth/kakao/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"accessToken\":\"sdk-token\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AUTH_400_1"));

		verifyNoInteractions(kakao, members);
	}

	@Test
	void refreshAcceptsKeepitRefreshTokenAndRotatesIt() throws Exception {
		var user = User.builder().kakaoId("42").nickname("회원").phone("01012345678").build();
		ReflectionTestUtils.setField(user, "id", 42L);
		when(users.lockById(42L)).thenReturn(Optional.of(user));
		var session = RefreshToken.builder().user(user).build();
		ReflectionTestUtils.setField(session, "id", 1L);
		when(sessions.findByUserId(42L)).thenReturn(Optional.of(session));
		var initial = loginTokens.issue(user);

		var response = mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + initial.refreshToken()))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
				.andReturn().getResponse().getContentAsByteArray();
		var data = json.readTree(response).path("data");
		assertThat(jwt.isAccessToken(data.path("accessToken").asString())).isTrue();
		assertThat(jwt.isRefreshToken(data.path("refreshToken").asString())).isTrue();
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, initial.refreshToken()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, initial.accessToken()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
		verifyNoInteractions(kakao, members);
	}
}
