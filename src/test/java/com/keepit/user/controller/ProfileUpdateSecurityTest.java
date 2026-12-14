package com.keepit.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.security.jwt.JwtProperties;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ProfileUpdateSecurityTest {

	private static final String PATH = "/api/v1/users/me";
	private static final String ORIGINAL_PHONE = "01012345678";
	private static final String NEW_PHONE = "01099887766";

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JwtProperties jwtProperties;

	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void deleteCreatedMembers() {
		// 커밋된 로그인 세션을 먼저 지우고 이 테스트가 만든 회원만 정리한다.
		for (Long userId : createdUserIds) {
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
			jdbc.update("DELETE FROM users WHERE id = ?", userId);
		}
	}

	@Test
	@DisplayName("토큰 없이 내 프로필을 수정하면 401 GLOBAL_401을 반환한다")
	void rejectsMissingAccessToken() throws Exception {
		// 값이 올바른 수정 요청을 준비해 인증 누락만 검사한다.
		User member = saveMember("profile-update-anonymous", "보안회원", ORIGINAL_PHONE);
		Map<String, Object> before = storedMember(member.getId());

		// 인증 없이 보낸 요청은 거절되고 저장된 회원은 그대로 남는다.
		mvc.perform(phoneUpdate())
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
		assertThat(storedMember(member.getId())).isEqualTo(before);
	}

	@Test
	@DisplayName("만료된 액세스 토큰으로 수정하면 401 GLOBAL_401을 반환한다")
	void rejectsExpiredAccessToken() throws Exception {
		// 실제 로그인 세션에 연결하고 같은 서명 키로 만료 시각만 과거인 토큰을 발급한다.
		User member = saveMember("profile-update-expired", "보안회원", ORIGINAL_PHONE);
		members.login(member.getKakaoId());
		Long sessionId = jdbc.queryForObject("SELECT id FROM refresh_tokens WHERE user_id = ?", Long.class, member.getId());
		JwtTokenProvider expiredTokenProvider = new JwtTokenProvider(new JwtProperties(
				jwtProperties.secret(), -60_000, jwtProperties.refreshTokenExpiration()));
		String expiredToken = expiredTokenProvider.createAccessToken(member.getId(), member.getRole().name(), sessionId);
		Map<String, Object> before = storedMember(member.getId());

		// 세션이 남아 있어도 만료된 토큰으로는 저장값을 바꿀 수 없다.
		mvc.perform(phoneUpdate().header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
		assertThat(storedMember(member.getId())).isEqualTo(before);
	}

	@Test
	@DisplayName("로그인 뒤 정지된 회원이 수정하면 403 AUTH_403_1을 반환한다")
	void rejectsSuspendedMembers() throws Exception {
		// 활성 상태에서 토큰을 받은 뒤 DB의 회원 상태를 정지로 바꾼다.
		User member = saveMember("profile-update-suspended", "보안회원", ORIGINAL_PHONE);
		String authorization = authorizationFor(member);
		jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", member.getId());
		Map<String, Object> before = storedMember(member.getId());

		// 토큰 발급 후 바뀐 상태가 요청에 반영되고 회원 정보는 그대로 남는다.
		mvc.perform(phoneUpdate().header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_1"));
		assertThat(storedMember(member.getId())).isEqualTo(before);
	}

	@Test
	@DisplayName("프로필 미등록 회원의 가입 토큰으로 수정하면 403 AUTH_403_2를 반환한다")
	void rejectsSignupTokens() throws Exception {
		// 실제 로그인에서 미등록 회원용 가입 토큰을 받는다.
		User member = saveMember("profile-update-signup", null, null);
		String signupToken = members.login(member.getKakaoId()).signupToken();
		Map<String, Object> before = storedMember(member.getId());

		// 프로필 수정 경로로 두 필수값을 보내도 등록되지 않는다.
		mvc.perform(phoneUpdate().part(textPart("nickname", "가입우회"))
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_2"));
		assertThat(storedMember(member.getId())).isEqualTo(before);
	}

	@Test
	@DisplayName("폼에 다른 회원 ID를 보내도 토큰의 본인 프로필만 수정한다")
	void ignoresAnotherMembersIdInTheForm() throws Exception {
		// 요청자와 폼에 넣을 다른 회원을 별도로 준비한다.
		User member = saveMember("profile-update-owner", "보안회원", ORIGINAL_PHONE);
		User other = saveMember("profile-update-other", "다른회원", "01022223333");
		String authorization = authorizationFor(member);
		Map<String, Object> otherBefore = storedMember(other.getId());

		// 본인 ID가 성공 응답에 담기고 본인 전화번호만 커밋된다.
		mvc.perform(phoneUpdate().part(textPart("userId", other.getId().toString()))
						.header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(member.getId().intValue()))
				.andExpect(jsonPath("$.data.phone").value(NEW_PHONE));
		assertThat(storedMember(member.getId())).containsEntry("nickname", "보안회원").containsEntry("phone", NEW_PHONE);
		assertThat(storedMember(other.getId())).isEqualTo(otherBefore);
	}

	@Test
	@DisplayName("정상 액세스 토큰으로 내 프로필을 수정하면 200 SUCCESS_200을 반환한다")
	void updatesWithAValidAccessToken() throws Exception {
		// 정지나 미등록 상태가 아닌 회원의 실제 액세스 토큰을 준비한다.
		User member = saveMember("profile-update-valid", "보안회원", ORIGINAL_PHONE);
		String authorization = authorizationFor(member);

		// 보안 필터를 통과한 PATCH가 연결된 경로에서 처리되고 변경을 커밋한다.
		mvc.perform(phoneUpdate().header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.phone").value(NEW_PHONE));
		assertThat(storedMember(member.getId())).containsEntry("nickname", "보안회원").containsEntry("phone", NEW_PHONE);
	}

	private User saveMember(String kakaoId, String nickname, String phone) {
		User member = users.saveAndFlush(User.builder().kakaoId(kakaoId).nickname(nickname).phone(phone).build());
		createdUserIds.add(member.getId());
		return member;
	}

	private String authorizationFor(User member) {
		return "Bearer " + members.login(member.getKakaoId()).accessToken();
	}

	private Map<String, Object> storedMember(Long userId) {
		return jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
	}

	private MockMultipartHttpServletRequestBuilder phoneUpdate() {
		return multipart(HttpMethod.PATCH, PATH).part(textPart("phone", NEW_PHONE));
	}

	private MockPart textPart(String name, String value) {
		return new MockPart(name, value.getBytes(StandardCharsets.UTF_8));
	}
}
