package com.keepit.user.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@Transactional
class ProfileQuerySecurityTest {

	private static final String PATH = "/api/v1/users/me";
	private static final String PHONE = "010-1234-5678";

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private EntityManager em;

	@Test
	@DisplayName("토큰 없이 내 프로필을 요청하면 401 GLOBAL_401을 반환한다")
	void rejectsAnonymousRequests() throws Exception {
		mvc.perform(get(PATH))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

	@Test
	@DisplayName("토큰 없이 다른 회원의 프로필을 요청하면 401 GLOBAL_401을 반환한다")
	void rejectsAnonymousRequestsForAnotherMembersProfile() throws Exception {
		// 조회 대상이 실제로 있어도 인증 없이 공개 프로필을 조회할 수 없다.
		User user = saveCompletedUser();
		mvc.perform(get("/api/v1/users/{userId}", user.getId()))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

	@Test
	@DisplayName("유효한 토큰이 있어도 정지된 회원은 403 AUTH_403_1을 받는다")
	void rejectsSuspendedMembers() throws Exception {
		// 로그인한 뒤 회원이 정지되면 기존 토큰으로도 조회할 수 없다.
		User user = saveCompletedUser();
		String authorization = authorizationFor(user);
		jdbc.update("update users set status = 'SUSPENDED' where id = ?", user.getId());

		mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_1"));
	}

	@Test
	@DisplayName("유효한 토큰이 있어도 프로필 미완성 회원은 403 AUTH_403_2를 받는다")
	void rejectsMembersWithIncompleteProfiles() throws Exception {
		// 발급된 토큰을 유지한 상태에서 전화번호를 비워 현재 프로필 상태를 검사하는지 확인한다.
		User user = saveCompletedUser();
		String authorization = authorizationFor(user);
		jdbc.update("update users set phone = null where id = ?", user.getId());

		mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_2"));
	}

	@Test
	@DisplayName("인증된 회원의 프로필은 공통 응답에 전화번호와 null 사진 URL을 포함한다")
	void returnsTheAuthenticatedMembersProfile() throws Exception {
		User user = saveCompletedUser();
		String authorization = authorizationFor(user);

		mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(user.getId().intValue()))
				.andExpect(jsonPath("$.data.nickname").value("보안테스트회원"))
				.andExpect(jsonPath("$.data.profileImageUrl").hasJsonPath())
				.andExpect(jsonPath("$.data.profileImageUrl").value(nullValue()))
				.andExpect(jsonPath("$.data.region.regionId").value(14))
				.andExpect(jsonPath("$.data.region.sido").value("서울"))
				.andExpect(jsonPath("$.data.region.sigungu").value("마포구"))
				.andExpect(jsonPath("$.data.phone").value(PHONE))
				.andExpect(jsonPath("$.data.clothesCount").value(0))
				.andExpect(jsonPath("$.data.inProgressRentalCount").value(0))
				.andExpect(jsonPath("$.data.completedRentalCount").value(0));
	}

	@Test
	@DisplayName("정상 액세스 토큰으로 이전 내 프로필 경로를 조회하면 404 GLOBAL_404를 반환한다")
	void returnsNotFoundForTheRemovedMyProfilePath() throws Exception {
		// 실제 로그인 토큰으로 보안 필터를 통과한 요청에서 이전 경로의 404를 확인한다.
		String authorization = authorizationFor(saveCompletedUser());
		mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("GLOBAL_404"));
	}

	private User saveCompletedUser() {
		return users.saveAndFlush(User.builder().kakaoId("profile-security-member").nickname("보안테스트회원")
				.phone(PHONE).build());
	}

	private String authorizationFor(User user) {
		// 실제 로그인 세션을 발급하고 요청의 회원 조회는 DB에서 다시 시작하게 한다.
		String accessToken = members.login(user.getKakaoId()).accessToken();
		em.flush();
		em.clear();
		return "Bearer " + accessToken;
	}

}
