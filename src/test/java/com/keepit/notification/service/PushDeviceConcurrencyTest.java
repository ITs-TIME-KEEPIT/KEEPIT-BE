package com.keepit.notification.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.user.entity.User;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "firebase.service-account-file=")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PushDeviceConcurrencyTest {

	private static final String PATH = "/api/v1/users/me/tokens";
	private static final String LOGOUT = "/api/v1/auth/logout";
	private static final int TIMEOUT_SECONDS = 30;

	@Autowired private MockMvc mvc;
	@Autowired private WebApplicationContext context;
	@Autowired @Qualifier("springSecurityFilterChain") private Filter securityFilterChain;
	@Autowired private JsonMapper json;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private UserRepository users;
	@Autowired private RefreshTokenRepository sessions;
	@Autowired private KakaoMemberService members;

	private final List<Long> memberIds = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		// 작업 스레드가 끝난 뒤 커밋된 기기와 세션을 지우고 회원을 정리한다.
		for (Long memberId : memberIds) {
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM users WHERE id = ?", memberId);
		}
	}

	@Test
	@DisplayName("같은 회원이 새 토큰을 동시에 등록해도 두 요청 모두 성공하고 한 행만 남는다")
	void registersSameNewTokenConcurrentlyForOneMember() throws Exception {
		// 한 세션에서 아직 등록되지 않은 토큰을 같은 시점에 두 번 보낸다.
		User member = createMember("same");
		String access = login(member);
		String token = "Fcm-Concurrent-Same-Member";
		assertThat(deviceOwners(token)).isEmpty();
		assertBothRegistered(sendTogether(request(access, token), request(access, token)));

		// 두 트랜잭션이 끝난 뒤 토큰의 소유자 행이 하나인지 확인한다.
		assertThat(deviceOwners(token)).containsExactly(member.getId());
	}

	@Test
	@DisplayName("두 회원이 같은 새 토큰을 동시에 등록하면 두 요청이 성공하고 한 회원만 소유한다")
	void registersSameNewTokenConcurrentlyForTwoMembers() throws Exception {
		// 서로 다른 회원 행을 잠그는 요청끼리 같은 새 토큰을 두고 경합하게 한다.
		User first = createMember("first");
		User second = createMember("second");
		String token = "Fcm-Concurrent-Different-Members";
		assertThat(deviceOwners(token)).isEmpty();
		assertBothRegistered(sendTogether(request(login(first), token), request(login(second), token)));

		// 반영 순서에 따라 어느 회원이 주인이든 토큰에 연결된 행은 하나여야 한다.
		assertThat(deviceOwners(token)).hasSize(1).allSatisfy(ownerId ->
				assertThat(ownerId).isIn(first.getId(), second.getId()));
	}

	@Test
	@DisplayName("같은 회원이 서로 다른 새 토큰을 동시에 등록하면 두 기기가 모두 남는다")
	void registersDifferentTokensConcurrentlyForOneMember() throws Exception {
		// 같은 세션에서 서로 다른 토큰을 보내 한 회원에 기기가 하나로 제한되지 않는지 확인한다.
		User member = createMember("distinct");
		String access = login(member);
		String first = "Fcm-Concurrent-Distinct-A";
		String second = "Fcm-Concurrent-Distinct-B";
		assertBothRegistered(sendTogether(request(access, first), request(access, second)));
		assertThat(jdbc.queryForList("SELECT token FROM push_devices WHERE user_id = ?", String.class, member.getId()))
				.containsExactlyInAnyOrder(first, second);
	}

	@Test
	@DisplayName("등록 요청의 인증 직후 로그아웃이 먼저 커밋되면 등록을 401로 거절한다")
	void rejectsRegistrationWhenLogoutCommitsAfterAuthentication() throws Exception {
		// 등록 요청이 실제 필터를 통과했는지 확인할 회원과 세션을 준비한다.
		User member = createMember("logout");
		String access = login(member);
		Long sessionId = sessions.findByUserId(member.getId()).orElseThrow().getId();
		String token = "Fcm-Concurrent-Logout";
		CountDownLatch authenticated = new CountDownLatch(1);
		CountDownLatch resume = new CountDownLatch(1);

		// JWT 필터 뒤에서 요청을 멈춰 인증된 요청이 컨트롤러에 도착하기 전에 로그아웃할 수 있게 한다.
		MockMvc delayed = webAppContextSetup(context).addFilters(securityFilterChain, (httpRequest, response, chain) -> {
			var authentication = SecurityContextHolder.getContext().getAuthentication();
			assertThat(authentication.getPrincipal()).isEqualTo(member.getId());
			assertThat(authentication.getDetails()).isEqualTo(sessionId);
			authenticated.countDown();
			try {
				assertThat(resume.await(TIMEOUT_SECONDS, SECONDS)).as("로그아웃 커밋 이후 등록 재개").isTrue();
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new ServletException(exception);
			}
			chain.doFilter(httpRequest, response);
		}).build();

		var executor = Executors.newSingleThreadExecutor();
		try {
			// 먼저 인증된 등록을 대기시키고 실제 로그아웃을 호출해 세션 삭제 커밋까지 확인한다.
			var registration = executor.submit(() -> delayed.perform(request(access, token)).andReturn());
			assertThat(authenticated.await(TIMEOUT_SECONDS, SECONDS)).as("등록 요청의 JWT 인증 통과").isTrue();
			mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
					.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SUCCESS_200"));
			assertThat(sessions.findByUserId(member.getId())).isEmpty();

			// 인증을 이미 통과했어도 등록 쪽이 종료된 세션을 다시 검사하고 기기를 남기지 않아야 한다.
			resume.countDown();
			MvcResult result = registration.get(TIMEOUT_SECONDS, SECONDS);
			status().isUnauthorized().match(result);
			jsonPath("$.code").value("GLOBAL_401").match(result);
			assertThat(deviceOwners(token)).isEmpty();
			assertThat(jdbc.queryForList("SELECT id FROM push_devices WHERE user_id = ?", Long.class, member.getId()))
					.isEmpty();
		} finally {
			// 단언이 실패해도 요청을 풀고 스레드가 끝난 뒤 DB 정리로 넘어간다.
			resume.countDown();
			executor.shutdownNow();
			assertThat(executor.awaitTermination(TIMEOUT_SECONDS, SECONDS)).isTrue();
		}
	}

	private List<MvcResult> sendTogether(MockHttpServletRequestBuilder first, MockHttpServletRequestBuilder second)
			throws Exception {
		// 두 요청이 각자의 작업 스레드에서 준비되면 같은 시작 신호를 보낸다.
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var firstResult = executor.submit(() -> performAfterSignal(first, ready, start));
			var secondResult = executor.submit(() -> performAfterSignal(second, ready, start));
			assertThat(ready.await(TIMEOUT_SECONDS, SECONDS)).as("등록 요청 두 개 준비").isTrue();
			start.countDown();
			return List.of(firstResult.get(TIMEOUT_SECONDS, SECONDS), secondResult.get(TIMEOUT_SECONDS, SECONDS));
		} finally {
			// 실패 시에도 대기 중인 작업을 정리해 다음 테스트와 데이터가 섞이지 않게 한다.
			executor.shutdownNow();
			assertThat(executor.awaitTermination(TIMEOUT_SECONDS, SECONDS)).isTrue();
		}
	}

	private MvcResult performAfterSignal(MockHttpServletRequestBuilder request, CountDownLatch ready, CountDownLatch start)
			throws Exception {
		ready.countDown();
		assertThat(start.await(TIMEOUT_SECONDS, SECONDS)).as("동시 등록 시작 신호 수신").isTrue();
		return mvc.perform(request).andReturn();
	}

	private void assertBothRegistered(List<MvcResult> results) throws Exception {
		// DB 행이 하나로 수렴해도 한 요청이 오류로 종료됐다면 실패로 처리한다.
		for (MvcResult result : results) {
			status().isOk().match(result);
			jsonPath("$.code").value("SUCCESS_200").match(result);
		}
	}

	private MockHttpServletRequestBuilder request(String access, String token) {
		// 경합하는 각 작업에서 실제 인증 헤더와 JSON을 가진 HTTP 요청을 보낸다.
		return put(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
				.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("token", token)));
	}

	private User createMember(String key) {
		// 다른 스레드에서도 읽을 수 있도록 회원 데이터를 먼저 커밋한다.
		User member = users.saveAndFlush(User.builder().kakaoId("push-race-" + key)
				.nickname("기기경합-" + key).phone("01012345678").build());
		memberIds.add(member.getId());
		return member;
	}

	private String login(User member) {
		return members.login(member.getKakaoId()).accessToken();
	}

	private List<Long> deviceOwners(String token) {
		return jdbc.queryForList("SELECT user_id FROM push_devices WHERE token = ?", Long.class, token);
	}
}
