package com.keepit.user.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionDefinition;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ProfileUpdateConcurrencyTest {

	private static final String PATH = "/api/v1/users/me";
	private static final String ORIGINAL_PHONE = "01012345678";
	private static final int TIMEOUT_SECONDS = 30;

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private PlatformTransactionManager transactions;

	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void deleteCreatedMembers() {
		// 두 요청이 끝나면 커밋된 로그인 세션부터 삭제하고 테스트 회원을 정리한다.
		for (Long userId : createdUserIds) {
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
			jdbc.update("DELETE FROM users WHERE id = ?", userId);
		}
	}

	@Test
	@DisplayName("두 회원이 같은 닉네임을 동시에 요청하면 한 명만 저장하고 다른 회원은 409를 받는다")
	void onlyOneMemberCanClaimTheSameNicknameConcurrently() throws Exception {
		// 두 작업 스레드에서 보이도록 회원과 세션을 먼저 커밋하고 이전 값을 읽는다.
		User first = saveMember("profile-update-race-first", "경합첫회원");
		User second = saveMember("profile-update-race-second", "경합둘회원");
		String firstAuthorization = authorizationFor(first);
		String secondAuthorization = authorizationFor(second);
		Map<String, Object> firstBefore = storedMember(first.getId());
		Map<String, Object> secondBefore = storedMember(second.getId());

		// 양끝 공백을 제거하면 같은 닉네임이 되는 두 요청을 동시에 시작한다.
		List<MvcResult> results = performConcurrently(
				updateRequest(firstAuthorization, "nickname", " Mint "),
				updateRequest(secondAuthorization, "nickname", "Mint"));
		MvcResult firstResult = results.get(0);
		MvcResult secondResult = results.get(1);

		// 한 요청만 성공하며 나머지 요청에는 닉네임 중복 코드가 내려온다.
		assertThat(List.of(firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus()))
				.containsExactlyInAnyOrder(200, 409);
		boolean firstWon = firstResult.getResponse().getStatus() == 200;
		MvcResult success = firstWon ? firstResult : secondResult;
		MvcResult conflict = firstWon ? secondResult : firstResult;
		User winner = firstWon ? first : second;
		User loser = firstWon ? second : first;
		jsonPath("$.code").value("SUCCESS_200").match(success);
		jsonPath("$.data.userId").value(winner.getId().intValue()).match(success);
		jsonPath("$.data.nickname").value("Mint").match(success);
		jsonPath("$.code").value("AUTH_409_2").match(conflict);

		// 정규화된 닉네임을 점유한 행은 승자 하나뿐이고 패자의 행은 그대로 남는다.
		assertThat(jdbc.queryForList("SELECT id FROM users WHERE TRIM(nickname) COLLATE utf8mb4_0900_bin = ?",
				Long.class, "Mint")).containsExactly(winner.getId());
		assertThat(storedMember(winner.getId())).containsEntry("nickname", "Mint").containsEntry("phone", ORIGINAL_PHONE);
		assertThat(storedMember(loser.getId())).isEqualTo(firstWon ? secondBefore : firstBefore);
	}

	@Test
	@DisplayName("같은 회원이 전화번호와 닉네임을 동시에 따로 수정해도 두 변경이 남는다")
	void keepsBothConcurrentChangesToTheSameMember() throws Exception {
		// 같은 액세스 토큰으로 서로 다른 필드 하나씩만 수정할 요청을 준비한다.
		User member = saveMember("profile-update-race-same", "경합한회원");
		String authorization = authorizationFor(member);
		String nickname = "경합새이름";
		String phone = "01099887766";

		// 첫 PATCH가 참여한 트랜잭션의 커밋을 늦춰 회원 행 잠금을 유지한다.
		var executor = Executors.newSingleThreadExecutor();
		try {
			var transaction = transactions.getTransaction(new DefaultTransactionDefinition());
			try {
				mvc.perform(updateRequest(authorization, "phone", phone))
						.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SUCCESS_200"));
				var second = executor.submit(() -> mvc.perform(updateRequest(authorization, "nickname", nickname))
						.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SUCCESS_200")).andReturn());

				// 두 번째 PATCH가 UPDATE가 아닌 회원 행의 잠금 조회에서 기다리는지 MySQL에서 확인한다.
				await().atMost(TIMEOUT_SECONDS, SECONDS).until(() -> jdbc.queryForObject("""
						SELECT COUNT(*) FROM information_schema.processlist
						WHERE id <> CONNECTION_ID() AND db = DATABASE() AND command IN ('Query', 'Execute')
						  AND LOWER(info) LIKE 'select%from users %for update%'
						""", Integer.class) > 0);
				assertThat(second.isDone()).isFalse();

				// 첫 커밋으로 잠금을 풀어야 두 번째 PATCH가 성공한다.
				transactions.commit(transaction);
				second.get(TIMEOUT_SECONDS, SECONDS);
			} finally {
				if (!transaction.isCompleted()) {
					transactions.rollback(transaction);
				}
			}
		} finally {
			executor.shutdownNow();
			assertThat(executor.awaitTermination(TIMEOUT_SECONDS, SECONDS)).isTrue();
		}

		// 두 요청이 커밋된 뒤 새 GET과 DB에 두 변경값이 함께 남는지 확인한다.
		mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(member.getId().intValue()))
				.andExpect(jsonPath("$.data.nickname").value(nickname))
				.andExpect(jsonPath("$.data.phone").value(phone));
		assertThat(storedMember(member.getId())).containsEntry("nickname", nickname).containsEntry("phone", phone);
	}

	private List<MvcResult> performConcurrently(MockMultipartHttpServletRequestBuilder firstRequest,
			MockMultipartHttpServletRequestBuilder secondRequest) throws Exception {
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			// 두 작업이 준비된 뒤 같은 래치를 열고 응답 대기 시간을 제한한다.
			var first = executor.submit(waitThenPerform(firstRequest, ready, start));
			var second = executor.submit(waitThenPerform(secondRequest, ready, start));
			assertThat(ready.await(TIMEOUT_SECONDS, SECONDS)).as("두 PATCH 작업이 준비됨").isTrue();
			start.countDown();
			return List.of(first.get(TIMEOUT_SECONDS, SECONDS), second.get(TIMEOUT_SECONDS, SECONDS));
		} finally {
			// 실패한 경우에도 작업 스레드를 종료한 뒤 DB 정리로 넘어간다.
			executor.shutdownNow();
			assertThat(executor.awaitTermination(TIMEOUT_SECONDS, SECONDS)).as("두 PATCH 작업 스레드가 종료됨").isTrue();
		}
	}

	private Callable<MvcResult> waitThenPerform(MockMultipartHttpServletRequestBuilder request,
			CountDownLatch ready, CountDownLatch start) {
		return () -> {
			ready.countDown();
			assertThat(start.await(TIMEOUT_SECONDS, SECONDS)).as("PATCH 시작 신호를 받음").isTrue();
			return mvc.perform(request).andReturn();
		};
	}

	private User saveMember(String kakaoId, String nickname) {
		User member = users.saveAndFlush(User.builder().kakaoId(kakaoId).nickname(nickname).phone(ORIGINAL_PHONE).build());
		createdUserIds.add(member.getId());
		return member;
	}

	private String authorizationFor(User member) {
		return "Bearer " + members.login(member.getKakaoId()).accessToken();
	}

	private Map<String, Object> storedMember(Long userId) {
		return jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
	}

	private MockMultipartHttpServletRequestBuilder updateRequest(String authorization, String field, String value) {
		MockPart textPart = new MockPart(field, value.getBytes(StandardCharsets.UTF_8));
		return multipart(HttpMethod.PATCH, PATH).part(textPart).header(HttpHeaders.AUTHORIZATION, authorization);
	}
}
