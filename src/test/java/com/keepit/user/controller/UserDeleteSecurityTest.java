package com.keepit.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.dto.LoginResult;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.global.security.jwt.JwtProperties;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class UserDeleteSecurityTest {

	private static final long KAKAO_ID = 83060001L;

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JwtProperties jwtProperties;
	@MockitoBean private KakaoOAuthClient kakao;

	private Long userId;

	@AfterEach
	void removeMember() {
		// 탈퇴 성공 후에는 카카오 ID가 사라지므로 생성한 회원의 PK로만 정리한다.
		if (userId != null) {
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
			jdbc.update("DELETE FROM users WHERE id = ?", userId);
		}
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"누락", "만료", "위조", "리프레시", "로그아웃"})
	@DisplayName("유효한 액세스 토큰과 현재 세션이 없으면 탈퇴를 거절한다")
	void rejectsInvalidCredentials(String kind) throws Exception {
		LoginResult login = login(true);
		Long sessionId = jdbc.queryForObject("SELECT id FROM refresh_tokens WHERE user_id = ?", Long.class, userId);

		// 만료는 동일한 서명 키로, 위조는 정상 토큰의 서명 첫 글자만 바꿔 재현한다.
		String token = switch (kind) {
			case "누락" -> null;
			case "만료" -> new JwtTokenProvider(new JwtProperties(jwtProperties.secret(), -60_000,
					jwtProperties.refreshTokenExpiration())).createAccessToken(userId, "USER", sessionId);
			case "위조" -> {
				String access = login.accessToken();
				int index = access.lastIndexOf('.') + 1;
				yield access.substring(0, index) + (access.charAt(index) == 'A' ? 'B' : 'A') + access.substring(index + 1);
			}
			case "리프레시" -> login.refreshToken();
			case "로그아웃" -> {
				mvc.perform(post("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.accessToken()))
						.andExpect(status().isOk());
				yield login.accessToken();
			}
			default -> throw new IllegalArgumentException(kind);
		};
		assertRejected(token, 401, "GLOBAL_401", "인증이 필요합니다.");
	}

	@Test
	@DisplayName("로그인 뒤 정지된 회원은 AUTH_403_1로 거절한다")
	void rejectsSuspendedMember() throws Exception {
		// 토큰 발급 후 정지된 회원도 탈퇴할 수 없도록 요청 직전에 상태를 바꾼다.
		LoginResult login = login(true);
		jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", userId);
		assertRejected(login.accessToken(), 403, "AUTH_403_1", "정지된 회원입니다.");
	}

	@Test
	@DisplayName("가입 토큰만 받은 미등록 회원은 AUTH_403_2로 거절한다")
	void rejectsSignupToken() throws Exception {
		// 프로필 등록에만 쓰는 가입 토큰으로 탈퇴를 요청하면 거절해야 한다.
		assertRejected(login(false).signupToken(), 403, "AUTH_403_2", "서비스를 이용하려면 프로필 등록을 완료해 주세요.");
	}

	@Test
	@DisplayName("탈퇴한 회원의 같은 토큰으로 다시 요청하면 카카오를 재호출하지 않고 401을 반환한다")
	void rejectsReplayAfterDeletion() throws Exception {
		String token = login(true).accessToken();
		when(kakao.unlink(KAKAO_ID)).thenReturn(KakaoUnlinkResult.UNLINKED);
		request(token).andExpect(status().isOk());
		verify(kakao).unlink(KAKAO_ID);

		// 첫 요청의 호출 기록을 지워 재요청만 따로 확인한다.
		clearInvocations(kakao);
		assertRejected(token, 401, "GLOBAL_401", "인증이 필요합니다.");
	}

	private LoginResult login(boolean complete) {
		User member = users.saveAndFlush(User.builder().kakaoId(Long.toString(KAKAO_ID))
				.nickname(complete ? "탈퇴보안회원" : null).phone(complete ? "01012345678" : null).build());
		userId = member.getId();
		return members.login(member.getKakaoId());
	}

	private ResultActions request(String token) throws Exception {
		var request = post("/api/v1/users/me/delete").contentType(MediaType.APPLICATION_JSON).content("{}");
		if (token != null) {
			request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
		}
		return mvc.perform(request);
	}

	private void assertRejected(String token, int httpStatus, String code, String message) throws Exception {
		// 인증 실패가 계정이나 세션을 바꾸지 않고 외부 호출 전에 끝나는지 확인한다.
		var member = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
		var sessions = jdbc.queryForList("SELECT * FROM refresh_tokens WHERE user_id = ?", userId);
		request(token).andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value(code))
				.andExpect(jsonPath("$.httpStatus").value(httpStatus))
				.andExpect(jsonPath("$.message").value(message));
		assertThat(jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId)).isEqualTo(member);
		assertThat(jdbc.queryForList("SELECT * FROM refresh_tokens WHERE user_id = ?", userId)).isEqualTo(sessions);
		verifyNoInteractions(kakao);
	}
}
