package com.keepit.auth;

import static com.keepit.image.FileDeletionTestSupport.awaitFileDeletions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.controller.LogoutController;
import com.keepit.auth.controller.UserDeleteController;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.exception.GlobalExceptionHandler;
import com.keepit.global.s3.FileUploader;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.global.oauth.kakao.dto.KakaoTokenInfo;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.security.web.method.annotation.CurrentSecurityContextArgumentResolver;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.MissingServletRequestParameterException;

@SpringBootTest(properties = "kakao.app-id=12345")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class KakaoFlowIntegrationTest {

	@Autowired MockMvc mvc;
	@Autowired JwtTokenProvider jwt;
	@Autowired UserRepository users;
	@MockitoSpyBean RefreshTokenRepository tokens;
	@Autowired JdbcTemplate jdbc;
	@Autowired PlatformTransactionManager transactionManager;
	@Autowired EntityManager em;
	@Autowired Clock clock;
	@Autowired KakaoMemberService members;
	@Autowired LogoutController logoutController;
	@Autowired UserDeleteController userDeleteController;
	@Autowired @Qualifier("fileDeletionExecutor") Executor fileDeletionExecutor;
	@Autowired GlobalExceptionHandler exceptionHandler;
	@MockitoBean KakaoOAuthClient kakao;
	@Autowired JsonMapper json;
	@MockitoBean FileUploader uploader;

	private static final String REFRESH = "/api/v1/auth/kakao/refresh";
	private static final String LOGOUT = "/api/v1/auth/logout";
	private static final String DELETE_USER = "/api/v1/auth/delete";

	private final List<Long> logoutFixtureMemberIds = new ArrayList<>();

	@AfterEach
	void cleanUpLogoutPushFixtures() {
		// 실패한 경우에도 이 테스트의 기기와 알림을 지워 FK로 연결된 작업까지 정리한다.
		for (Long memberId : logoutFixtureMemberIds) {
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", memberId);
		}
	}

	private ResultActions login(long kakaoId) throws Exception {
		String token = "sdk-token-" + kakaoId;
		when(kakao.getTokenInfo(token)).thenReturn(new KakaoTokenInfo(kakaoId, 12345L, 3600L));
		return submitToken(token);
	}

	private ResultActions submitToken(String token) throws Exception {
		return mvc.perform(post("/api/v1/auth/kakao/login")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
	}

	private JsonNode authenticatedLogin(long kakaoId) throws Exception {
		// 카카오 로그인 API가 발급한 KEEPIT 토큰을 응답에서 꺼낸다.
		var response = login(kakaoId).andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andReturn().getResponse();
		return json.readTree(response.getContentAsByteArray()).path("data");
	}

	private String signupLogin(long kakaoId) throws Exception {
		// 가입 토큰의 주체가 현재 카카오 ID에 연결된 회원인지 확인한다.
		var response = login(kakaoId).andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"))
				.andExpect(jsonPath("$.data.signupToken").isString())
				.andExpect(jsonPath("$.data.accessToken").doesNotExist())
				.andExpect(jsonPath("$.data.refreshToken").doesNotExist())
				.andReturn().getResponse();
		String signup = json.readTree(response.getContentAsByteArray()).at("/data/signupToken").asString();
		assertThat(jwt.getMemberId(signup)).isEqualTo(users.findByKakaoId(Long.toString(kakaoId)).orElseThrow().getId());
		return signup;
	}

	private void withdraw(long kakaoId, String accessToken) throws Exception {
		// 외부 연결 해제만 대체하고 회원 비식별 처리와 세션 삭제는 실제 탈퇴 API로 커밋한다.
		when(kakao.unlink(kakaoId)).thenReturn(KakaoUnlinkResult.UNLINKED);
		mvc.perform(post(DELETE_USER).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
						.contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SUCCESS_200"));
		assertThat(users.findByKakaoId(Long.toString(kakaoId))).isEmpty();
		assertDeleted(jwt.getMemberId(accessToken));
	}

	private void assertDeleted(Long id) {
		// 재가입 이후에도 옛 행은 개인정보와 세션이 없는 탈퇴 상태여야 한다.
		User deleted = users.findById(id).orElseThrow();
		assertThat(deleted.getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(deleted.getDeletedAt()).isNotNull();
		assertThat(deleted.getKakaoId()).isNull();
		assertThat(deleted.getNickname()).isNull();
		assertThat(deleted.getPhone()).isNull();
		assertThat(tokens.findByUserId(id)).isEmpty();
	}

	private ResultActions getClothes(String accessToken) throws Exception {
		// 액세스 토큰으로 보호된 옷 목록을 조회한다.
		return mvc.perform(get("/api/v1/clothes").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
	}

	@Test
	void kakaoLoginRejectsMissingOrMalformedAuthorization() throws Exception {
		mvc.perform(post("/api/v1/auth/kakao/login"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_1"));
		mvc.perform(post("/api/v1/auth/kakao/login")
				.header(HttpHeaders.AUTHORIZATION, "Basic sdk-token"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_1"));
	}

	@Test
	void refreshRotatesKeepitTokensAndRejectsThePreviousRefreshToken() throws Exception {
		users.saveAndFlush(User.builder().kakaoId("24150").nickname("갱신회원").phone("01012345678").build());
		var login = members.login("24150");

		var response = mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + login.refreshToken()))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
				.andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath("$.data.userId").value(login.userId().intValue()))
				.andReturn().getResponse().getContentAsByteArray();
		var data = json.readTree(response).path("data");
		String access = data.path("accessToken").asString();
		String refresh = data.path("refreshToken").asString();
		assertThat(jwt.isAccessToken(access)).isTrue();
		assertThat(access).isNotEqualTo(login.accessToken());
		assertThat(jwt.isRefreshToken(refresh)).isTrue();
		assertThat(refresh).isNotEqualTo(login.refreshToken());

		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, login.refreshToken()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, refresh)).andExpect(status().isOk());
	}

	@Test
	void refreshRequiresARefreshToken() throws Exception {
		mvc.perform(post(REFRESH))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_4"));
		String access = jwt.createAccessToken(1L, "USER", 1L);
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
	}

	@Test
	void concurrentRefreshRequestsCanUseTheSameTokenOnlyOnce() throws Exception {
		users.saveAndFlush(User.builder().kakaoId("24151").nickname("동시갱신").phone("01012345678").build());
		String refresh = members.login("24151").refreshToken();
		var pool = Executors.newFixedThreadPool(2);
		var gate = new CountDownLatch(1);
		Callable<Integer> request = () -> {
			gate.await();
			return mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, refresh))
					.andReturn().getResponse().getStatus();
		};
		try {
			var first = pool.submit(request);
			var second = pool.submit(request);
			gate.countDown();
			assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
					.containsExactlyInAnyOrder(200, 401);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void refreshWaitsForTheMemberRowLock() throws Exception {
		// 재발급에 사용할 회원과 토큰을 준비한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24152").nickname("락대기").phone("01012345678").build());
		String refresh = members.login("24152").refreshToken();
		var pool = Executors.newFixedThreadPool(2);
		var locked = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var requestStarted = new CountDownLatch(1);
		try {
			// 별도 트랜잭션에서 회원 행을 잠그고 해제 신호까지 잠금을 유지한다.
			var lockFuture = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				users.lockById(user.getId()).orElseThrow();
				locked.countDown();
				awaitQuietly(release);
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

			// 재발급 스레드가 시작된 뒤 1초 안에 요청이 끝나지 않는지 확인한다.
			var refreshFuture = pool.submit(() -> {
				requestStarted.countDown();
				return mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, refresh))
						.andReturn().getResponse().getStatus();
			});
			assertThat(requestStarted.await(10, TimeUnit.SECONDS)).isTrue();
			assertThatThrownBy(() -> refreshFuture.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			// 잠금을 해제한 트랜잭션이 끝나면 재발급이 성공하는지 확인한다.
			release.countDown();
			lockFuture.get(30, TimeUnit.SECONDS);
			assertThat(refreshFuture.get(30, TimeUnit.SECONDS)).isEqualTo(200);
		} finally {
			// 검증이 실패해도 잠금 해제를 알리고 스레드 풀을 정리한다.
			release.countDown();
			pool.shutdownNow();
		}
	}

	private static void awaitQuietly(CountDownLatch latch) {
		// 해제 신호를 최대 10초 기다리고 인터럽트 상태를 복구한다.
		try {
			assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Test
	void refreshChecksTheStoredTokenBeforeTheMemberStatus() throws Exception {
		// 회원을 등록하고 토큰을 한 번 교체해 이전 토큰과 현재 토큰을 준비한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24153").nickname("정지갱신").phone("01012345678").build());
		String rotated = members.login("24153").refreshToken();
		var response = mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, rotated))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		String current = json.readTree(response).path("data").path("refreshToken").asString();
		String storedHash = tokens.findByUserId(user.getId()).orElseThrow().getTokenHash();

		// 현재 토큰을 유지한 채 회원을 정지한다.
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", user.getId());

		// 이전 토큰은 토큰 검증에서 401, 현재 토큰은 회원 상태 검사에서 403을 받는다.
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, rotated))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, current))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_1"));

		// 거절된 요청이 저장된 토큰 해시를 바꾸지 않았는지 확인한다.
		assertThat(tokens.findByUserId(user.getId()).orElseThrow().getTokenHash()).isEqualTo(storedHash);

		// 회원을 활성 상태로 복구하면 현재 토큰으로 재발급할 수 있다.
		jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", user.getId());
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, current)).andExpect(status().isOk());
	}

	@Test
	@DisplayName("한 기기에서 탈퇴하면 두 기기의 액세스 토큰과 마지막 리프레시 토큰이 무효가 된다")
	void deletionRevokesTokensOnBothDevices() throws Exception {
		User user = users.saveAndFlush(User.builder().kakaoId("83060101").nickname("탈퇴두기기").phone("01012345678").build());
		String first = authenticatedLogin(83060101).path("accessToken").asString();
		var second = authenticatedLogin(83060101);
		String secondAccess = second.path("accessToken").asString();
		assertThat(first).isNotEqualTo(secondAccess);
		for (String access : List.of(first, secondAccess)) {
			getClothes(access).andExpect(status().isOk());
		}

		// 첫 기기의 액세스 토큰으로 두 기기가 공유하는 세션을 종료한다.
		when(kakao.unlink(83060101L)).thenReturn(KakaoUnlinkResult.UNLINKED);
		mvc.perform(post(DELETE_USER).header(HttpHeaders.AUTHORIZATION, "Bearer " + first)
						.contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk());
		verify(kakao).unlink(83060101L);
		assertThat(tokens.findByUserId(user.getId())).isEmpty();
		assertThat(users.findById(user.getId()).orElseThrow().getStatus()).isEqualTo(UserStatus.DELETED);

		// 필터의 액세스 토큰 검증과 리프레시 API의 세션 검증을 각각 확인한다.
		for (String access : List.of(first, secondAccess)) {
			getClothes(access).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		}
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + second.path("refreshToken").asString()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
	}

	@Test
	@DisplayName("옛 세션에서 인증을 마친 탈퇴 요청이 재로그인 뒤 도착해도 새 계정 정보와 세션은 유지된다")
	void delayedDeletionCannotRevokeNewSession() throws Exception {
		User user = users.saveAndFlush(User.builder().kakaoId("83060102").nickname("탈퇴지연").phone("01012345678").build());
		String oldAccess = authenticatedLogin(83060102).path("accessToken").asString();
		Long oldSession = jwt.readRequestIdentity(oldAccess).orElseThrow().sessionId();
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)).andExpect(status().isOk());
		var newLogin = authenticatedLogin(83060102);
		Long newSession = tokens.findByUserId(user.getId()).orElseThrow().getId();
		assertThat(newSession).isNotEqualTo(oldSession);
		var before = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", user.getId());

		// 필터를 다시 통과시키지 않고 인증 시점의 principal과 세션 ID를 컨트롤러에 전달한다.
		var delayed = standaloneSetup(userDeleteController).setControllerAdvice(exceptionHandler)
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver(), new CurrentSecurityContextArgumentResolver())
				.build();
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user.getId(), null,
				List.of(new SimpleGrantedAuthority("ROLE_USER")));
		authentication.setDetails(oldSession);
		SecurityContextHolder.getContext().setAuthentication(authentication);
		try {
			delayed.perform(post(DELETE_USER).contentType(MediaType.APPLICATION_JSON).content("{}"))
					.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		} finally {
			SecurityContextHolder.clearContext();
		}

		// 새 세션의 액세스와 갱신이 모두 가능해야 한다.
		verify(kakao, never()).unlink(anyLong());
		assertThat(jdbc.queryForMap("SELECT * FROM users WHERE id = ?", user.getId())).isEqualTo(before);
		assertThat(tokens.findByUserId(user.getId()).orElseThrow().getId()).isEqualTo(newSession);
		getClothes(newLogin.path("accessToken").asString()).andExpect(status().isOk());
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + newLogin.path("refreshToken").asString()))
				.andExpect(status().isOk());
	}

	@ParameterizedTest
	@ValueSource(ints = {0, 2})
	@DisplayName("세션 삭제가 한 건이 아니면 알림·사유·파일 삭제 작업을 롤백하고 카카오 호출 전에 401을 반환한다")
	void failedSessionDeletionRollsBackCleanup(int deletedRows) throws Exception {
		long kakaoId = 83060103L + deletedRows;
		String key = "profiles/withdraw-session-failure-" + deletedRows + ".jpg";
		User user = users.saveAndFlush(User.builder().kakaoId(Long.toString(kakaoId)).nickname("탈퇴롤백" + deletedRows)
				.phone("01012345678").profileImageKey(key).build());
		Long userId = user.getId();
		String token = authenticatedLogin(kakaoId).path("accessToken").asString();
		Long sessionId = tokens.findByUserId(userId).orElseThrow().getId();
		jdbc.update("""
				INSERT INTO notifications (user_id, type, created_at, updated_at)
				VALUES (?, 'ADMIN_STATUS_CHANGED', NOW(6), NOW(6))
				""", userId);
		var before = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
		var session = jdbc.queryForMap("SELECT * FROM refresh_tokens WHERE user_id = ?", userId);
		var notifications = jdbc.queryForList("SELECT * FROM notifications WHERE user_id = ?", userId);

		// 실제 필터를 통과한 뒤 조건부 DELETE의 결과만 바꿔 앞선 DB 변경이 되돌아가는지 본다.
		doReturn(deletedRows).when(tokens).deleteSessionByUserIdAndId(userId, sessionId);
		mvc.perform(post(DELETE_USER).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reasonCode\":\"ETC\",\"reasonDetail\":\"세션삭제실패검증\"}"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		verify(tokens).deleteSessionByUserIdAndId(userId, sessionId);
		verify(kakao, never()).unlink(anyLong());
		// 잘못 제출된 삭제가 남아 있어도 세션 실패 직후의 미호출 검증을 통과하지 않게 한다.
		awaitFileDeletions(fileDeletionExecutor);
		verify(uploader, never()).delete(any());
		assertThat(jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId)).isEqualTo(before);
		assertThat(jdbc.queryForMap("SELECT * FROM refresh_tokens WHERE user_id = ?", userId)).isEqualTo(session);
		assertThat(jdbc.queryForList("SELECT * FROM notifications WHERE user_id = ?", userId)).isEqualTo(notifications);
		assertThat(jdbc.queryForList("SELECT id FROM user_delete_reasons WHERE reason_detail = '세션삭제실패검증'")).isEmpty();
		assertThat(jdbc.queryForList("SELECT id FROM file_deletion_tasks WHERE image_key = ?", key)).isEmpty();
		getClothes(token).andExpect(status().isOk());
	}

	@Test
	void logoutDeletesTheSessionAndInvalidatesItsTokens() throws Exception {
		// 두 기기에서 카카오 로그인 API를 호출해 같은 세션의 액세스 토큰을 받는다.
		User user = users.saveAndFlush(User.builder().kakaoId("24690").nickname("로그아웃회원").phone("01012345678").build());
		String firstAccess = authenticatedLogin(24690).path("accessToken").asString();
		var secondLogin = authenticatedLogin(24690);
		String secondAccess = secondLogin.path("accessToken").asString();
		Long sessionId = tokens.findByUserId(user.getId()).orElseThrow().getId();
		assertThat(firstAccess).isNotEqualTo(secondAccess);
		for (String access : List.of(firstAccess, secondAccess)) {
			assertThat(jwt.readRequestIdentity(access).orElseThrow().sessionId()).isEqualTo(sessionId);
			getClothes(access).andExpect(status().isOk());
		}

		// 로그아웃할 회원의 두 기기와 작업, 비교할 다른 회원의 기기와 작업을 준비한다.
		User other = users.saveAndFlush(User.builder().kakaoId("24699").nickname("로그아웃상대회원")
				.phone("01012345678").build());
		Long notificationId = prepareLogoutPushRows(user.getId(), "logout-first", "logout-second");
		Long otherNotificationId = prepareLogoutPushRows(other.getId(), "logout-other");
		assertThat(pushTokens(user.getId())).containsExactlyInAnyOrder("logout-first", "logout-second");
		assertThat(pushTaskIds(notificationId)).hasSize(2);
		List<Long> otherTaskIds = pushTaskIds(otherNotificationId);
		assertThat(otherTaskIds).hasSize(1);

		// 첫 번째 기기에서 로그아웃하면 성공 응답을 캐시하지 않고 세션 행을 삭제한다.
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + firstAccess))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data").doesNotExist());
		assertThat(tokens.findByUserId(user.getId())).isEmpty();

		// 해당 회원의 기기와 작업만 지워지고 알림함 기록과 다른 회원의 발송 정보는 남는다.
		assertThat(pushTokens(user.getId())).isEmpty();
		assertThat(pushTaskIds(notificationId)).isEmpty();
		assertThat(jdbc.queryForList("SELECT id FROM notifications WHERE user_id = ?", Long.class, user.getId()))
				.containsExactly(notificationId);
		assertThat(pushTokens(other.getId())).containsExactly("logout-other");
		assertThat(pushTaskIds(otherNotificationId)).isEqualTo(otherTaskIds);

		// 두 기기의 기존 액세스 토큰과 마지막 리프레시 토큰이 모두 무효화된다.
		for (String access : List.of(firstAccess, secondAccess)) {
			getClothes(access).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		}
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + firstAccess))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + secondLogin.path("refreshToken").asString()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));

		// 세 번째 로그인으로 새 세션을 열어도 이전 액세스 토큰은 계속 거절된다.
		String newAccess = authenticatedLogin(24690).path("accessToken").asString();
		assertThat(tokens.findByUserId(user.getId()).orElseThrow().getId()).isNotEqualTo(sessionId);
		getClothes(newAccess).andExpect(status().isOk());
		for (String access : List.of(firstAccess, secondAccess)) {
			getClothes(access).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		}
	}

	@Test
	void logoutAlreadyAuthenticatedForAnOldSessionPreservesTheNewSession() throws Exception {
		// 첫 세션의 액세스 토큰과 행 ID를 확보한 뒤 정상 로그아웃하고 다시 로그인한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24691").nickname("로그아웃재로그인").phone("01012345678").build());
		String oldAccess = authenticatedLogin(24691).path("accessToken").asString();
		Long oldSessionId = jwt.readRequestIdentity(oldAccess).orElseThrow().sessionId();
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess)).andExpect(status().isOk());
		var newLogin = authenticatedLogin(24691);
		Long newSessionId = tokens.findByUserId(user.getId()).orElseThrow().getId();
		assertThat(newSessionId).isNotEqualTo(oldSessionId);

		// 새 세션에서 등록한 기기와 작업을 준비해 이전 세션이 삭제할 수 없는지 확인한다.
		Long notificationId = prepareLogoutPushRows(user.getId(), "logout-new-session");
		List<Long> taskIds = pushTaskIds(notificationId);
		assertThat(taskIds).hasSize(1);

		// 첫 세션에서 필터를 통과한 뒤 지연된 요청을 실제 컨트롤러와 서비스에 전달한다.
		var delayedLogout = standaloneSetup(logoutController).setControllerAdvice(exceptionHandler)
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver(), new CurrentSecurityContextArgumentResolver())
				.build();
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user.getId(), null,
				List.of(new SimpleGrantedAuthority("ROLE_USER")));
		authentication.setDetails(oldSessionId);
		SecurityContextHolder.getContext().setAuthentication(authentication);
		try {
			delayedLogout.perform(post(LOGOUT))
					.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		} finally {
			SecurityContextHolder.clearContext();
		}

		// 지연 요청이 거절된 뒤에도 새 세션의 행이 남아 있고 두 토큰을 사용할 수 있다.
		assertThat(tokens.findByUserId(user.getId()).orElseThrow().getId()).isEqualTo(newSessionId);
		assertThat(pushTokens(user.getId())).containsExactly("logout-new-session");
		assertThat(pushTaskIds(notificationId)).isEqualTo(taskIds);
		getClothes(newLogin.path("accessToken").asString()).andExpect(status().isOk());
		mvc.perform(post(REFRESH).header(HttpHeaders.AUTHORIZATION, "Bearer " + newLogin.path("refreshToken").asString()))
				.andExpect(status().isOk());
	}

	private Long prepareLogoutPushRows(Long memberId, String... deviceTokens) {
		// 알림 하나와 기기별 작업을 실제 DB에 준비해 로그아웃의 삭제 범위를 확인한다.
		logoutFixtureMemberIds.add(memberId);
		jdbc.update("""
				INSERT INTO notifications (user_id, type, created_at, updated_at)
				VALUES (?, 'REQUEST_ARRIVED', NOW(6), NOW(6))
				""", memberId);
		Long notificationId = jdbc.queryForObject("SELECT id FROM notifications WHERE user_id = ?", Long.class, memberId);
		for (String deviceToken : deviceTokens) {
			jdbc.update("""
					INSERT INTO push_devices (user_id, token, last_registered_at, created_at, updated_at)
					VALUES (?, ?, NOW(6), NOW(6), NOW(6))
					""", memberId, deviceToken);
			jdbc.update("""
					INSERT INTO push_delivery_tasks (notification_id, push_device_id, next_attempt_at, created_at, updated_at)
					SELECT ?, id, NOW(6), NOW(6), NOW(6) FROM push_devices WHERE token = ?
					""", notificationId, deviceToken);
		}
		return notificationId;
	}

	private List<String> pushTokens(Long memberId) {
		return jdbc.queryForList("SELECT token FROM push_devices WHERE user_id = ?", String.class, memberId);
	}

	private List<Long> pushTaskIds(Long notificationId) {
		return jdbc.queryForList("SELECT id FROM push_delivery_tasks WHERE notification_id = ? ORDER BY id",
				Long.class, notificationId);
	}

	@Test
	void logoutRequiresAnAccessToken() throws Exception {
		// 미등록 회원의 가입 토큰은 로그인 세션을 종료하는 데 쓸 수 없다.
		String signup = members.login("24692").signupToken();
		mvc.perform(post(LOGOUT))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + signup))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_2"));
	}

	@Test
	void logoutRejectsSuspendedMembers() throws Exception {
		// 유효한 세션을 발급한 뒤 회원을 정지해 필터의 회원 상태 검사를 확인한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24693").nickname("로그아웃정지").phone("01012345678").build());
		String access = "Bearer " + members.login("24693").accessToken();
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", user.getId());

		// 정지 회원의 요청이 거절되면 세션은 유지된다.
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, access))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_1"));
		assertThat(tokens.findByUserId(user.getId())).isPresent();
	}

	@Test
	void logoutChecksRevocationBeforeSuspension() throws Exception {
		// 폐기한 액세스 토큰과 새 세션의 액세스 토큰을 준비한 뒤 회원을 정지한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24695").nickname("폐기토큰정지").phone("01012345678").build());
		String revokedAccess = authenticatedLogin(24695).path("accessToken").asString();
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + revokedAccess)).andExpect(status().isOk());
		String currentAccess = authenticatedLogin(24695).path("accessToken").asString();
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", user.getId());

		// 정지 상태여도 폐기된 세션은 먼저 거절되고, 정지를 해제하면 현재 세션은 계속 동작한다.
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + revokedAccess))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", user.getId());
		getClothes(currentAccess).andExpect(status().isOk());
	}

	@Test
	void logoutRejectsSignupTokenAfterProfileRegistration() throws Exception {
		// 가입 토큰과 필수 약관 동의로 프로필 등록을 완료하고 응답에서 액세스 토큰을 받는다.
		String signup = "Bearer " + members.login("24696").signupToken();
		var response = mvc.perform(agreedProfileRequest().header(HttpHeaders.AUTHORIZATION, signup)
				.param("nickname", "등록후로그아웃").param("phone", "01012345678"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andReturn().getResponse();
		String access = json.readTree(response.getContentAsByteArray()).path("data").path("accessToken").asString();

		// 남아 있던 가입 토큰은 거절되며 등록을 완료한 세션은 계속 동작한다.
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, signup))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		getClothes(access).andExpect(status().isOk());
	}

	@Test
	void logoutRejectsKeepitRefreshToken() throws Exception {
		// 같은 로그인에서 발급한 액세스 토큰과 리프레시 토큰을 준비한다.
		users.saveAndFlush(User.builder().kakaoId("24697").nickname("갱신토큰종료").phone("01012345678").build());
		var login = authenticatedLogin(24697);

		// 리프레시 토큰만으로는 로그아웃할 수 없으며 액세스 토큰은 계속 동작한다.
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + login.path("refreshToken").asString()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		getClothes(login.path("accessToken").asString()).andExpect(status().isOk());
	}

	@Test
	void logoutWaitsForTheMemberRowLock() throws Exception {
		// 로그아웃할 회원과 세션을 준비한다.
		User user = users.saveAndFlush(User.builder().kakaoId("24694").nickname("로그아웃잠금").phone("01012345678").build());
		String access = "Bearer " + members.login("24694").accessToken();
		var pool = Executors.newFixedThreadPool(2);
		var locked = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var requestStarted = new CountDownLatch(1);
		try {
			// 별도 트랜잭션에서 회원 행을 잠그고 해제 신호를 기다린다.
			var lockFuture = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				users.lockById(user.getId()).orElseThrow();
				locked.countDown();
				awaitQuietly(release);
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

			// 잠금이 유지되는 동안 로그아웃 요청이 끝나지 않는지 확인한다.
			var logoutFuture = pool.submit(() -> {
				requestStarted.countDown();
				return mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, access))
						.andReturn().getResponse().getStatus();
			});
			assertThat(requestStarted.await(10, TimeUnit.SECONDS)).isTrue();
			assertThatThrownBy(() -> logoutFuture.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			// 회원 행 잠금을 해제한 뒤 로그아웃이 완료되고 세션이 삭제되는지 확인한다.
			release.countDown();
			lockFuture.get(30, TimeUnit.SECONDS);
			assertThat(logoutFuture.get(30, TimeUnit.SECONDS)).isEqualTo(200);
			assertThat(tokens.findByUserId(user.getId())).isEmpty();
		} finally {
			// 검증에 실패해도 잠금과 스레드를 정리한다.
			release.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void springDefaultLogoutPathRequiresAuthentication() throws Exception {
		// 기본 로그아웃 필터가 처리하던 경로도 인증 규칙을 따른다.
		mvc.perform(post("/logout"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
	}

	@Test
	void firstAndInterruptedLoginShareOnePendingUser() throws Exception {
		login(24101).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"))
				.andExpect(jsonPath("$.data.signupToken").isString()).andExpect(jsonPath("$.data.accessToken").doesNotExist())
				.andExpect(header().string("Cache-Control", "no-store"));
		Long id = users.findByKakaoId("24101").orElseThrow().getId();
		login(24101).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"));
		assertThat(users.findByKakaoId("24101").orElseThrow().getId()).isEqualTo(id);
		assertThat(tokens.findByUserId(id)).isEmpty();
	}

	@Test
	@DisplayName("카카오 첫 로그인으로 생성된 회원은 다시 로그인해도 기본 지역을 유지한다")
	void firstAndSecondKakaoLoginKeepTheDefaultRegion() throws Exception {
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);

		// 첫 로그인으로 저장된 회원의 기본 지역을 트랜잭션 안에서 조회한다.
		login(24154).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"));
		Long userId = transaction.execute(status -> {
			User user = users.findByKakaoId("24154").orElseThrow();
			assertThat(user.getRegion().getId()).isEqualTo(14);
			return user.getId();
		});

		// 같은 카카오 계정으로 다시 로그인하면 회원과 기본 지역이 모두 유지된다.
		login(24154).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PROFILE_REQUIRED"));
		transaction.executeWithoutResult(status -> {
			User user = users.findByKakaoId("24154").orElseThrow();
			assertThat(user.getId()).isEqualTo(userId);
			assertThat(user.getRegion().getId()).isEqualTo(14);
		});
	}

	@Test
	void completedSuspendedAndDeletedMembersTakeDifferentRoutes() throws Exception {
		User user = users.saveAndFlush(User.builder().kakaoId("24102").nickname("완료").phone("01012345678").build());
		login(24102).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath("$.data.refreshToken").isString());
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", user.getId());
		login(24102).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_1"));

		// 정지가 풀린 후 실제 탈퇴하고, 다음 로그인으로 만들어진 회원과 옛 행을 비교한다.
		jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", user.getId());
		withdraw(24102, authenticatedLogin(24102).path("accessToken").asString());
		String signup = signupLogin(24102);
		assertThat(jwt.getMemberId(signup)).isNotEqualTo(user.getId());
		assertRegistrationUnchanged(jwt.getMemberId(signup));
		assertDeleted(user.getId());
	}

	@Test
	void simultaneousFirstLoginCreatesOneMember() throws Exception {
		var pool = Executors.newFixedThreadPool(2);
		var gate = new CountDownLatch(1);
		try {
			var a = pool.submit(() -> { gate.await(); return members.login("24103"); });
			var b = pool.submit(() -> { gate.await(); return members.login("24103"); });
			gate.countDown();
			Long first = jwt.getMemberId(a.get(30, TimeUnit.SECONDS).signupToken());
			Long second = jwt.getMemberId(b.get(30, TimeUnit.SECONDS).signupToken());
			assertThat(first).isEqualTo(second);
			assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE kakao_id='24103'", Long.class))
					.isEqualTo(1L);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void upstreamFailureProducesCommonErrorBeforeUserWrite() throws Exception {
		doThrow(new org.springframework.web.client.ResourceAccessException("timeout")).when(kakao).getTokenInfo("network-failure");
		submitToken("network-failure").andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.code").value("AUTH_502_1"));
	}

	@Test
	void kakaoBadRequestDistinguishesTemporaryFailureFromInvalidCredentials() throws Exception {
		when(kakao.getTokenInfo("service-failure")).thenThrow(kakaoError(400, "{\"code\":-1}"));
		submitToken("service-failure").andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("AUTH_502_1"));
		when(kakao.getTokenInfo("invalid-token")).thenThrow(kakaoError(400, "{\"code\":-401}"));
		submitToken("invalid-token").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_1"));
		when(kakao.getTokenInfo("expired-token")).thenThrow(kakaoError(401, "{\"code\":-401}"));
		submitToken("expired-token").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_1"));
		when(kakao.getTokenInfo("empty-error")).thenThrow(kakaoError(400, ""));
		submitToken("empty-error").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_1"));
		when(kakao.getTokenInfo("malformed-error")).thenThrow(kakaoError(400, "invalid json"));
		submitToken("malformed-error").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_1"));
	}

	private static HttpClientErrorException kakaoError(int status, String json) {
		return new HttpClientErrorException(HttpStatus.valueOf(status), "Kakao error",
				json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
	}

	private static final String PROFILE = "/api/v1/users/profile";
	private static final String NICKNAME_AVAILABILITY = "/api/v1/users/nickname/availability";

	private static MockMultipartHttpServletRequestBuilder agreedProfileRequest() {
		// 동의와 무관한 등록 시나리오는 요청마다 두 필수값을 갖춘 새 폼을 만든다.
		return multipart(PROFILE).param("termsAgreed", "true").param("privacyAgreed", "true");
	}

	private static MockMultipartFile validProfilePhoto() {
		// 동의 검사에 도달하지 않으면 실제 업로드까지 진행할 수 있는 JPEG를 사용한다.
		return new MockMultipartFile("profileImage", "face.jpg", "image/jpeg",
				new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49});
	}

	@ParameterizedTest
	@CsvSource(textBlock = """
			24161, true, false
			24163, true, 0
			24164, true, no
			24165, true, off
			24167, false, true
			24169, 0, true
			24170, no, true
			24171, off, true
			""")
	void rejectsFalseRequiredAgreementsWithoutSideEffects(
			String kakaoId, String termsAgreed, String privacyAgreed) throws Exception {
		// 두 동의 필드를 모두 보내 false로 변환된 값이 서비스에서 거절되는지 확인한다.
		String signup = members.login(kakaoId).signupToken();
		var request = multipart(PROFILE).file(validProfilePhoto())
				.header("Authorization", "Bearer " + signup)
				.param("nickname", "동의" + kakaoId).param("phone", "01012345678")
				.param("termsAgreed", termsAgreed).param("privacyAgreed", privacyAgreed);
		mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_5"));
		assertRegistrationUnchanged(jwt.getMemberId(signup));
	}

	@ParameterizedTest
	@CsvSource(textBlock = """
			24160, nickname
			24166, phone
			24172, termsAgreed
			24173, privacyAgreed
			""")
	void rejectsEachMissingRequiredFieldWithoutSideEffects(String kakaoId, String missingField) throws Exception {
		// 유효한 폼에서 필수 필드를 하나씩 빼 바인딩 단계에서 거절되는지 확인한다.
		String signup = members.login(kakaoId).signupToken();
		var request = multipart(PROFILE).file(validProfilePhoto()).header("Authorization", "Bearer " + signup);
		Map.of("nickname", "동의" + kakaoId, "phone", "01012345678", "termsAgreed", "true", "privacyAgreed", "true")
				.forEach((name, value) -> {
					if (!name.equals(missingField)) {
						request.param(name, value);
					}
				});
		mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		assertRegistrationUnchanged(jwt.getMemberId(signup));
	}

	@ParameterizedTest
	@CsvSource(textBlock = """
			24162, true, ''
			24168, '', true
			24174, '  ', true
			""")
	void rejectsRequiredAgreementsThatConvertToNull(String kakaoId, String termsAgreed, String privacyAgreed)
			throws Exception {
		// 빈 문자열이나 공백은 Boolean null로 변환돼 필수 파라미터 누락으로 처리된다.
		String signup = members.login(kakaoId).signupToken();
		mvc.perform(multipart(PROFILE).file(validProfilePhoto()).header("Authorization", "Bearer " + signup)
				.param("nickname", "동의" + kakaoId).param("phone", "01012345678")
				.param("termsAgreed", termsAgreed).param("privacyAgreed", privacyAgreed))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"))
				.andExpect(result -> assertThat(result.getResolvedException())
						.isInstanceOfSatisfying(MissingServletRequestParameterException.class,
								exception -> assertThat(exception.isMissingAfterConversion()).isTrue()));
		assertRegistrationUnchanged(jwt.getMemberId(signup));
	}

	private void assertRegistrationUnchanged(Long userId) {
		// 거절된 폼은 저장소를 호출하지 않고 프로필, 동의 시각, 세션을 비워 둔다.
		verifyNoInteractions(uploader);
		User saved = users.findById(userId).orElseThrow();
		assertThat(saved.getNickname()).isNull();
		assertThat(saved.getPhone()).isNull();
		assertThat(saved.getProfileImageKey()).isNull();
		assertThat(saved.getTermsAgreedAt()).isNull();
		assertThat(saved.getPrivacyAgreedAt()).isNull();
		assertThat(tokens.findByUserId(userId)).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(textBlock = """
			24176, TRUE
			24177, yes
			24178, on
			24179, 1
			24180, ' true '
			""")
	void acceptsSpringBooleanSpellingsOfTrue(String kakaoId, String agreement) throws Exception {
		// 두 필드가 모두 true로 변환되면 등록을 완료한다.
		String signup = members.login(kakaoId).signupToken();
		Long userId = jwt.getMemberId(signup);
		mvc.perform(multipart(PROFILE).header("Authorization", "Bearer " + signup)
				.param("nickname", "동의" + kakaoId).param("phone", "01012345678")
				.param("termsAgreed", agreement).param("privacyAgreed", agreement))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"));

		// 등록이 완료되면 두 동의에 같은 서버 시각이 기록된다.
		User saved = users.findById(userId).orElseThrow();
		assertThat(saved.getTermsAgreedAt()).isNotNull().isEqualTo(saved.getPrivacyAgreedAt());
	}

	@Test
	void unparseableAgreementIsRejectedBeforeRegistrationChecks() throws Exception {
		// 토큰과 사진이 유효해도 동의 값을 변환할 수 없으면 요청 파라미터 오류로 응답한다.
		String signup = members.login("24181").signupToken();
		Long userId = jwt.getMemberId(signup);
		mvc.perform(multipart(PROFILE).file(validProfilePhoto()).header("Authorization", "Bearer " + signup)
				.param("nickname", "동의변환실패").param("phone", "01012345678")
				.param("termsAgreed", "abc").param("privacyAgreed", "true"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("GLOBAL_400_3"));

		// 파라미터 변환에서 거절되면 사진 업로드, 프로필 저장, 동의 기록, 세션 발급이 일어나지 않는다.
		assertRegistrationUnchanged(userId);

		// 동의 값 변환은 컨트롤러 진입 전에 실행되므로 토큰이 없어도 같은 400이 우선하는 것이 의도된 동작이다.
		mvc.perform(multipart(PROFILE).param("nickname", "동의변환실패").param("phone", "01012345678")
				.param("termsAgreed", "abc").param("privacyAgreed", "true"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
	}

	@Test
	void existingRegistrationErrorsTakePrecedenceOverInvalidConsent() throws Exception {
		// 등록 토큰과 입력값 오류는 같은 잘못된 동의가 들어와도 기존 코드로 응답한다.
		String signup = members.login("24175").signupToken();
		Long userId = jwt.getMemberId(signup);
		String bearer = "Bearer " + signup;
		mvc.perform(invalidAgreementProfileRequest().param("nickname", "동의우선순위").param("phone", "01012345678"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_2"));
		mvc.perform(invalidAgreementProfileRequest().header("Authorization", bearer)
				.param("nickname", "<b>").param("phone", "01012345678"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_2"));
		mvc.perform(invalidAgreementProfileRequest().header("Authorization", bearer)
				.param("nickname", "동의우선순위").param("phone", "010-1234-5678"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_3"));

		// 토큰을 발급받은 뒤 회원이 정지되거나 탈퇴하면 현재 상태를 먼저 검사한다.
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", userId);
		mvc.perform(invalidAgreementProfileRequest().header("Authorization", bearer)
				.param("nickname", "동의우선순위").param("phone", "01012345678"))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_1"));
		// 정지를 해제하고 가입을 마친 뒤 탈퇴하면 이전 가입 토큰 오류가 동의 오류보다 우선한다.
		jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", userId);
		var completed = register(signupLogin(24175), "동의우선순위").andExpect(status().isOk()).andReturn().getResponse();
		withdraw(24175, json.readTree(completed.getContentAsByteArray()).at("/data/accessToken").asString());
		mvc.perform(invalidAgreementProfileRequest().header("Authorization", bearer)
				.param("nickname", "동의우선순위").param("phone", "01012345678"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_2"));

		// 새 등록 토큰으로 완료한 계정은 같은 토큰을 재제출하면 완료 오류를 반환한다.
		String fresh = signupLogin(24175);
		assertThat(jwt.getMemberId(fresh)).isNotEqualTo(userId);
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + fresh)
				.param("nickname", "동의우선순위").param("phone", "01012345678")).andExpect(status().isOk());
		mvc.perform(invalidAgreementProfileRequest().header("Authorization", "Bearer " + fresh)
				.param("nickname", "동의우선순위").param("phone", "01012345678"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH_409_1"));
	}

	private static MockMultipartHttpServletRequestBuilder invalidAgreementProfileRequest() {
		// 두 값을 모두 보내 바인딩을 통과한 뒤 서비스의 오류 우선순위를 확인한다.
		return multipart(PROFILE).param("termsAgreed", "false").param("privacyAgreed", "true");
	}

	@Test
	void submitOptionalPhotoAndLoginAgain() throws Exception {
		// 프로필 등록 전에는 두 필수 동의에 대한 시각이 없어야 한다.
		String signup = members.login("24110").signupToken();
		Long userId = jwt.getMemberId(signup);
		String bearer = "Bearer " + signup;
		User before = users.findById(userId).orElseThrow();
		assertThat(before.getTermsAgreedAt()).isNull();
		assertThat(before.getPrivacyAgreedAt()).isNull();

		// 닉네임과 전화번호 검증에 실패하면 프로필이 미완료 상태로 남는다.
		mvc.perform(agreedProfileRequest().header("Authorization", bearer)
				.param("nickname", "").param("phone", "01012345678"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_2"));
		mvc.perform(agreedProfileRequest().header("Authorization", bearer)
				.param("nickname", "새회원").param("phone", "  "))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_3"));
		assertThat(users.findByKakaoId("24110").orElseThrow().isProfileComplete()).isFalse();

		// 사진을 생략해도 두 동의에 같은 서버 시각을 기록하고 로그인을 완료한다.
		mvc.perform(agreedProfileRequest().header("Authorization", bearer)
				.param("nickname", " 새회원 ").param("phone", "01012345678"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"));
		User registered = users.findById(userId).orElseThrow();
		assertThat(registered.getNickname()).isEqualTo("새회원");
		assertThat(registered.getTermsAgreedAt()).isNotNull().isEqualTo(registered.getPrivacyAgreedAt());

		// 같은 토큰으로 다시 제출해도 두 시각은 유지되고 이후 로그인은 완료 상태다.
		mvc.perform(agreedProfileRequest().header("Authorization", bearer)
				.param("nickname", "덮어쓰기").param("phone", "01099990000"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH_409_1"));
		User afterRetry = users.findById(userId).orElseThrow();
		assertThat(afterRetry.getTermsAgreedAt()).isEqualTo(registered.getTermsAgreedAt());
		assertThat(afterRetry.getPrivacyAgreedAt()).isEqualTo(registered.getPrivacyAgreedAt());
		login(24110).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"));
	}

	@Test
	void emptyBrowserFileInputIsOptionalButNamedEmptyFileIsRejected() throws Exception {
		// 동의를 마친 요청으로 파일명이 있는 빈 사진을 제출해 파일 검증을 확인한다.
		String token = "Bearer " + members.login("24115").signupToken();
		var damaged = new MockMultipartFile("profileImage", "empty.jpg", "image/jpeg", new byte[0]);
		mvc.perform(agreedProfileRequest().file(damaged).header("Authorization", token)
				.param("nickname", "닉네임").param("phone", "01012345678"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IMAGE_400_1"));
		// 브라우저에서 파일을 선택하지 않은 경우는 사진 없이 등록한다.
		var noSelection = new MockMultipartFile("profileImage", "", "application/octet-stream", new byte[0]);
		mvc.perform(agreedProfileRequest().file(noSelection).header("Authorization", token)
				.param("nickname", "닉네임").param("phone", "01012345678"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"));
	}

	@Test
	void signupCredentialCanOnlyFinishTheSameRegistration() throws Exception {
		// 실제 가입과 탈퇴를 거친 뒤 같은 카카오 계정에 새 미등록 회원을 만든다.
		String old = signupLogin(24111);
		Long oldId = jwt.getMemberId(old);
		var registered = register(old, "이전등록").andExpect(status().isOk()).andReturn().getResponse();
		withdraw(24111, json.readTree(registered.getContentAsByteArray()).at("/data/accessToken").asString());
		String fresh = signupLogin(24111);
		Long newUserId = jwt.getMemberId(fresh);
		assertThat(newUserId).isNotEqualTo(oldId);

		// 동의가 유효해도 탈퇴 전 가입 토큰으로는 등록을 마칠 수 없다.
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + old)
				.param("nickname", "새등록").param("phone", "01012345678")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("AUTH_401_2"));

		// 같은 카카오 계정으로 받은 새 토큰은 새 회원의 프로필만 완성한다.
		assertRegistrationUnchanged(newUserId);
		assertDeleted(oldId);
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + fresh)
				.param("nickname", "새등록").param("phone", "01012345678")).andExpect(status().isOk());
		assertThat(users.findById(newUserId).orElseThrow().isProfileComplete()).isTrue();
		assertDeleted(oldId);
	}

	@Test
	void rollbackAlsoDeletesNewPhoto() throws Exception {
		// 유효한 등록 폼에 대해 저장소가 컬럼보다 긴 키를 반환하도록 준비한다.
		String signup = members.login("24112").signupToken();
		String oversizedKey = "p".repeat(256);
		when(uploader.upload(any(), org.mockito.ArgumentMatchers.eq("profiles"))).thenReturn(oversizedKey);
		// 필수 동의와 사진을 제출한 뒤 DB 저장에서 실패하도록 한다.
		mvc.perform(agreedProfileRequest().file(validProfilePhoto()).header("Authorization", "Bearer " + signup)
				.param("nickname", "롤백").param("phone", "01012345678")).andExpect(status().isInternalServerError());

		// 프로필과 두 동의 시각이 롤백되며 새 사진과 로그인 세션도 남지 않는다.
		User saved = users.findByKakaoId("24112").orElseThrow();
		assertThat(saved.isProfileComplete()).isFalse();
		assertThat(saved.getTermsAgreedAt()).isNull();
		assertThat(saved.getPrivacyAgreedAt()).isNull();
		verify(uploader).delete(oversizedKey);
		assertThat(tokens.findByUserId(jwt.getMemberId(signup))).isEmpty();
	}

	@Test
	void protectedRouteRequiresActiveCompletedUserAndAccessToken() throws Exception {
		String path = "/api/v1/clothes";
		mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		User user = users.saveAndFlush(User.builder().kakaoId("24120").build());
		String signup = members.login("24120").signupToken();
		mvc.perform(get(path).header("Authorization", "Bearer " + signup))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_2"));
		jdbc.update("UPDATE users SET nickname='회원',phone='01012345678' WHERE id=?", user.getId());
		String access = "Bearer " + members.login("24120").accessToken();
		jdbc.update("UPDATE users SET phone=NULL WHERE id=?", user.getId());
		mvc.perform(get(path).header("Authorization", access)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_2"));
		jdbc.update("UPDATE users SET nickname='회원',phone='01012345678' WHERE id=?", user.getId());
		mvc.perform(get(path).header("Authorization", access)).andExpect(status().isOk());
		mvc.perform(get(path).header("Authorization", "Bearer " + signup)).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GLOBAL_401"));
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", user.getId());
		mvc.perform(get(path).header("Authorization", access)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("AUTH_403_1"));
		mvc.perform(get(path).header("Authorization", "Bearer " + jwt.createRefreshToken(user.getId())))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void profileRequiresSignupCredential() throws Exception {
		User user = users.saveAndFlush(User.builder().kakaoId("24121").build());
		// 필수 필드를 갖췄을 때 헤더 누락과 액세스 토큰 사용은 등록 토큰 오류로 응답한다.
		mvc.perform(agreedProfileRequest().param("nickname", "새회원").param("phone", "01012345678"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_2"));
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + jwt.createAccessToken(user.getId(), "USER", 1L))
				.param("nickname", "새회원").param("phone", "01012345678"))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_2"));
		// 필수 필드도 빠졌다면 토큰 검사에 앞서 바인딩 단계에서 거절된다.
		mvc.perform(multipart(PROFILE)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		mvc.perform(get("/api/v1/auth/unknown")).andExpect(status().isUnauthorized());
	}

	@Test
	void keepitTokensAcceptOptionalCaseInsensitiveBearerScheme() throws Exception {
		// 등록 토큰은 Bearer 없이 보내도 프로필 등록에 쓸 수 있다.
		String signup = members.login("24125").signupToken();
		var registered = mvc.perform(agreedProfileRequest().header("Authorization", signup)
				.param("nickname", "접두사생략").param("phone", "01012345678"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andReturn().getResponse();
		String access = json.readTree(registered.getContentAsByteArray()).get("data").get("accessToken").asString();

		// 액세스 토큰은 접두사 생략·소문자·대문자 스킴 모두 같은 회원으로 인증한다.
		for (String header : new String[] {access, "bearer " + access, "BEARER " + access}) {
			mvc.perform(get("/api/v1/clothes").header("Authorization", header)).andExpect(status().isOk());
		}

		// 다른 스킴이나 공백이 섞인 값은 토큰으로 보지 않는다.
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Basic " + access))
				.andExpect(status().isUnauthorized());
		mvc.perform(agreedProfileRequest().header("Authorization", "Basic " + members.login("24126").signupToken())
				.param("nickname", "거부").param("phone", "01012345678"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void interruptedSignupCompletesOnceAndThirdLoginRotatesToken() throws Exception {
		var first = login(24130).andExpect(status().isOk()).andReturn().getResponse();
		var firstData = json.readTree(first.getContentAsByteArray()).get("data");
		assertThat(firstData.get("status").asString()).isEqualTo("PROFILE_REQUIRED");
		long userId = jwt.getMemberId(firstData.get("signupToken").asString());

		// 첫 앱 세션을 버리고 두 번째 로그인 응답만 사용한다.
		var second = login(24130).andExpect(status().isOk()).andReturn().getResponse();
		String signup = json.readTree(second.getContentAsByteArray()).get("data").get("signupToken").asString();
		assertThat(jwt.getMemberId(signup)).isEqualTo(userId);
		// 두 번째 토큰으로 동의와 프로필을 제출하면 처음 생성된 회원으로 로그인한다.
		var submitted = mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + signup)
				.param("nickname", "완료회원").param("phone", "01012345678"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(userId)).andReturn().getResponse();
		String savedHash = tokens.findByUserId(userId).orElseThrow().getTokenHash();
		String access = json.readTree(submitted.getContentAsByteArray()).get("data").get("accessToken").asString();
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Bearer " + access)).andExpect(status().isOk());

		// 세 번째 로그인에서는 등록 화면 없이 일반 토큰을 받고 동일한 한 행을 회전한다.
		login(24130).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath("$.data.userId").value(userId));
		assertThat(tokens.findByUserId(userId).orElseThrow().getTokenHash()).isNotEqualTo(savedHash);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE user_id=?", Long.class, userId)).isOne();
	}

	@Test
	void twoConcurrentProfileSubmissionsHaveOnlyOneWinner() throws Exception {
		String signup = members.login("24131").signupToken();
		var gate = new CountDownLatch(1);
		var pool = Executors.newFixedThreadPool(2);
		// 서로 다른 폼 빌더로 유효한 요청 두 건을 동시에 제출한다.
		java.util.concurrent.Callable<Integer> submit = () -> {
			gate.await();
			return mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + signup)
					.param("nickname", "동시제출").param("phone", "01012345678")).andReturn().getResponse().getStatus();
		};
		try {
			var a = pool.submit(submit);
			var b = pool.submit(submit);
			gate.countDown();
			assertThat(java.util.List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)))
					.containsExactlyInAnyOrder(200, 409);
		} finally {
			pool.shutdownNow();
		}
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE user_id=?", Long.class,
				jwt.getMemberId(signup))).isOne();
	}

	@Test
	void enforcesNicknameLengthAndPreservesLeadingPhoneZeroes() throws Exception {
		String token = members.login("24135").signupToken();
		String name = "가나다라마Ab123";
		assertThat(name).hasSize(10);
		// 양끝 공백을 뺀 닉네임이 1자이거나 11자이면 거절한다.
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + token)
				.param("nickname", " 가 ").param("phone", "00123456"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_2"));
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + token)
				.param("nickname", name + "김").param("phone", "00123456"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_2"));
		// 한글·영문·숫자를 섞은 10자 닉네임은 양끝 공백만 빼고 저장하며 전화번호의 앞자리 0을 보존한다.
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + token)
				.param("nickname", " " + name + " ").param("phone", "00123456")).andExpect(status().isOk());
		var saved = users.findByKakaoId("24135").orElseThrow();
		assertThat(saved.getNickname()).isEqualTo(name);
		assertThat(jdbc.queryForObject("""
				SELECT COLUMN_TYPE FROM information_schema.columns
				WHERE table_schema=database() AND table_name='users' AND column_name='nickname'
				""", String.class)).isEqualTo("varchar(20)");
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM information_schema.columns
				WHERE table_schema=database() AND table_name='users' AND column_name='auth_generation'
				""", Integer.class)).isZero();
		assertThat(saved.getPhone()).isEqualTo("00123456");
		String access = members.login("24135").accessToken();
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Bearer " + access)).andExpect(status().isOk());
	}

	@Test
	void nicknameAvailabilityIsPublicAndCaseSensitive() throws Exception {
		// 앞뒤 공백이 남아 있는 기존 닉네임도 등록 때와 같은 기준으로 비교한다.
		users.saveAndFlush(User.builder().kakaoId("24291").nickname("  Maple  ").build());
		availability(" Maple ").andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store")))
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.size()").value(1))
				.andExpect(jsonPath("$.data.available").isBoolean())
				.andExpect(jsonPath("$.data.available").value(false));
		for (String nickname : List.of("maple", "가A")) {
			availability(nickname).andExpect(status().isOk())
					.andExpect(jsonPath("$.data.size()").value(1))
					.andExpect(jsonPath("$.data.available").isBoolean())
					.andExpect(jsonPath("$.data.available").value(true));
		}

		// 공개 GET은 인증 헤더를 무시하고 같은 경로의 POST는 인증을 요구한다.
		mvc.perform(get(NICKNAME_AVAILABILITY).param("nickname", "maple")
						.header(HttpHeaders.AUTHORIZATION, "Bearer garbage"))
				.andExpect(status().isOk());
		mvc.perform(post(NICKNAME_AVAILABILITY).param("nickname", "maple"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void nicknameAvailabilityDistinguishesMissingAndInvalidInput() throws Exception {
		// 파라미터 자체를 보내지 않으면 누락 오류를 반환하는지 확인한다.
		mvc.perform(get(NICKNAME_AVAILABILITY)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
		// 파라미터가 있어도 닉네임 규칙을 위반하면 입력 오류를 반환한다.
		for (String nickname : List.of("", "   ", "가_나", "\t가나", "12345678901")) {
			availability(nickname).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("AUTH_400_2"));
		}
	}

	@Test
	void onlyDeletedMembersReleaseTheirNicknames() throws Exception {
		// 닉네임을 등록한 회원을 각각 탈퇴와 정지 상태로 바꾼다.
		users.saveAndFlush(User.builder().kakaoId("24292").nickname("탈퇴71").phone("01012345678").build());
		User suspended = users.saveAndFlush(User.builder().kakaoId("24293").nickname("정지71").build());
		availability("탈퇴71").andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(false));
		withdraw(24292, authenticatedLogin(24292).path("accessToken").asString());
		jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", suspended.getId());

		// 탈퇴 회원의 닉네임만 즉시 사용 가능해진다.
		availability("탈퇴71").andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(true));
		availability("정지71").andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(false));
		register(signupLogin(24292), "정지71").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("AUTH_409_2"));
	}

	private ResultActions availability(String nickname) throws Exception {
		// 인증 헤더 없이 닉네임을 쿼리 파라미터로 보내 공개 API를 호출한다.
		return mvc.perform(get(NICKNAME_AVAILABILITY).param("nickname", nickname));
	}

	@Test
	void twoMembersCompetingForTheSameNicknameCanRetryAfterConflict() throws Exception {
		String first = members.login("24140").signupToken();
		String second = members.login("24141").signupToken();
		// 두 회원 모두 사용 가능하다는 응답을 받아도 닉네임은 등록 전까지 예약되지 않는다.
		for (String signupToken : List.of(first, second)) {
			mvc.perform(get(NICKNAME_AVAILABILITY).param("nickname", "Cafe")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(true));
		}
		var gate = new CountDownLatch(1);
		var pool = Executors.newFixedThreadPool(2);
		try {
			// 양끝 공백을 제거하면 같은 닉네임이 되는 두 요청을 동시에 보낸다.
			var one = pool.submit(() -> { gate.await(); return register(first, " Cafe ").andReturn().getResponse(); });
			var two = pool.submit(() -> { gate.await(); return register(second, "Cafe").andReturn().getResponse(); });
			gate.countDown();
			var a = one.get(30, TimeUnit.SECONDS);
			var b = two.get(30, TimeUnit.SECONDS);
			assertThat(java.util.List.of(a.getStatus(), b.getStatus())).containsExactlyInAnyOrder(200, 409);
			var conflict = a.getStatus() == 409 ? a : b;
			assertThat(json.readTree(conflict.getContentAsByteArray()).path("code").asString()).isEqualTo("AUTH_409_2");
			register(a.getStatus() == 409 ? first : second, "새별").andExpect(status().isOk());
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void registrationAcceptsNicknamesDifferingOnlyByCase() throws Exception {
		// 서로 다른 두 회원이 대소문자만 다른 닉네임으로 각각 등록한다.
		register(members.login("24144").signupToken(), "Kiwi").andExpect(status().isOk());
		register(members.login("24145").signupToken(), "kiwi").andExpect(status().isOk());
	}

	@Test
	void anotherMemberCanClaimReleasedNicknameBeforeRejoining() throws Exception {
		// 공백을 뺀 닉네임은 기존 회원이 탈퇴하기 전까지 중복이다.
		User previous = users.saveAndFlush(User.builder().kakaoId("24142").nickname("  Olive ").phone("01000000000").build());
		String pending = members.login("24143").signupToken();
		register(pending, "Olive").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH_409_2"));

		// 탈퇴 직후 다른 회원이 먼저 등록하면 재가입 회원도 새 닉네임을 골라야 한다.
		withdraw(24142, authenticatedLogin(24142).path("accessToken").asString());
		register(pending, "Olive").andExpect(status().isOk());
		String rejoining = signupLogin(24142);
		assertThat(jwt.getMemberId(rejoining)).isNotEqualTo(previous.getId());
		register(rejoining, "Olive").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH_409_2"));
		register(rejoining, "Lemon").andExpect(status().isOk());
		assertThat(users.findById(jwt.getMemberId(pending)).orElseThrow().getNickname()).isEqualTo("Olive");
		assertThat(users.findById(jwt.getMemberId(rejoining)).orElseThrow().getNickname()).isEqualTo("Lemon");
		assertDeleted(previous.getId());
	}

	private ResultActions register(String token, String nickname) throws Exception {
		// 닉네임 중복이 있는지 확인할 수 있도록 다른 필드는 유효한 값으로 제출한다.
		return mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + token)
				.param("nickname", nickname).param("phone", "01000000000"));
	}

	@Test
	void rejectsMarkupControlsAndNonAsciiPhoneCharacters() throws Exception {
		String token = "Bearer " + members.login("24136").signupToken();
		// 허용 범위 밖의 문자나 공백이 남거나 닉네임이 너무 짧으면 거절한다.
		for (String nickname : List.of("<b>이름</b>", "이름\n끝", "이름\u202E끝", "   ",
				"가 나", "가_나", "옷장정리중!", "Café", "e\u0301e", "ㄱ나", "Ａ１", "가",
				"\t가나", "가나\n", "\u00A0가나")) {
			mvc.perform(agreedProfileRequest().header("Authorization", token)
					.param("nickname", nickname).param("phone", "01012345678"))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_2"));
		}
		for (String phone : List.of("", " 0101234", "0101234 ", "010-1234", "+8210", "１２３", "١٢٣", "01\n02")) {
			mvc.perform(agreedProfileRequest().header("Authorization", token)
					.param("nickname", "이름").param("phone", phone))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_3"));
		}
		assertThat(users.findByKakaoId("24136").orElseThrow().isProfileComplete()).isFalse();
	}

	@Test
	void protectedRouteDoesNotTreatLegacyWhitespaceAsACompleteProfile() throws Exception {
		User existing = users.saveAndFlush(User.builder().kakaoId("24138").nickname("공백검사계정").phone("01012345678").build());
		String auth = "Bearer " + members.login("24138").accessToken();
		for (String blank : java.util.List.of(" ", "\t\n", "\u2003\u3000", "\u001c")) {
			jdbc.update("UPDATE users SET nickname=? WHERE id=?", blank, existing.getId());
			mvc.perform(get("/api/v1/clothes").header("Authorization", auth))
					.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_403_2"));
		}
	}

	@Test
	void existingProfileWithFormattedPhoneRemainsUsable() throws Exception {
		User existing = users.saveAndFlush(User.builder().kakaoId("24137").nickname("기존 회원").phone("010-1234-5678").build());
		String first = members.login("24137").accessToken();
		members.login("24137");
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Bearer " + first)).andExpect(status().isOk());
		assertThat(users.findById(existing.getId()).orElseThrow().getPhone()).isEqualTo("010-1234-5678");
	}

	@Test
	@DisplayName("같은 카카오 계정으로 가입과 탈퇴를 반복해도 매번 다른 회원 ID를 발급한다")
	void repeatedSignupAndDeletionNeverReusesMemberIds() throws Exception {
		long kakaoId = 83080011L;
		var ids = new HashSet<Long>();
		for (int cycle = 0; cycle < 3; cycle++) {
			// 같은 닉네임을 다시 등록해도 이전에 발급한 회원 ID를 재사용할 수 없다.
			String signup = signupLogin(kakaoId);
			Long id = jwt.getMemberId(signup);
			assertThat(ids.add(id)).isTrue();
			var response = register(signup, "반복가입83").andExpect(status().isOk())
					.andExpect(jsonPath("$.data.userId").value(id.intValue())).andReturn().getResponse();

			// 매회 실제 탈퇴가 커밋된 뒤 지금까지의 모든 회원 행을 다시 확인한다.
			withdraw(kakaoId, json.readTree(response.getContentAsByteArray()).at("/data/accessToken").asString());
			ids.forEach(this::assertDeleted);
		}
		verify(kakao, times(3)).unlink(kakaoId);
	}

	@Test
	@DisplayName("재가입하면 옛 옷과 완료 거래가 새 회원의 목록과 집계에 포함되지 않는다")
	void rejoinedMemberDoesNotInheritClothesOrRentalHistory() throws Exception {
		// 옛 회원의 집계에 실제로 반영되는 옷과 완료 거래를 준비한다.
		User owner = users.saveAndFlush(User.builder().kakaoId("83080012").nickname("옛옷주인83").phone("01012345678").build());
		User borrower = users.saveAndFlush(User.builder().kakaoId("83080013").nickname("옛대여자83").phone("01087654321").build());
		Rental rental = completedRental(owner.getId(), borrower.getId());
		try {
			String oldAccess = authenticatedLogin(83080012).path("accessToken").asString();
			mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccess))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data.clothesCount").value(1))
					.andExpect(jsonPath("$.data.completedRentalCount").value(1));

			// 같은 카카오 계정으로 새 프로필을 등록하고 회원 ID와 집계가 분리되는지 확인한다.
			withdraw(83080012, oldAccess);
			String signup = signupLogin(83080012);
			Long newId = jwt.getMemberId(signup);
			assertThat(newId).isNotEqualTo(owner.getId());
			var response = register(signup, "새옷주인83").andExpect(status().isOk()).andReturn().getResponse();
			String bearer = "Bearer " + json.readTree(response.getContentAsByteArray()).at("/data/accessToken").asString();
			mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(newId.intValue()))
					.andExpect(jsonPath("$.data.clothesCount").value(0))
					.andExpect(jsonPath("$.data.inProgressRentalCount").value(0))
					.andExpect(jsonPath("$.data.completedRentalCount").value(0));

			// 새 회원의 목록은 비어 있고 옛 거래 ID를 알아도 상세를 볼 수 없다.
			mvc.perform(get("/api/v1/users/me/clothes").header(HttpHeaders.AUTHORIZATION, bearer))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
			mvc.perform(get("/api/v1/users/me/rentals").param("role", "OWNER").header(HttpHeaders.AUTHORIZATION, bearer))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
			mvc.perform(get("/api/v1/rentals/{id}", rental.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
					.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("RENTAL_403_1"));

			// 거래 상대에게 새 전화번호가 노출되지 않고 옷과 거래의 소유자는 옛 회원으로 남는다.
			String borrowerAccess = authenticatedLogin(83080013).path("accessToken").asString();
			mvc.perform(get("/api/v1/rentals/{id}", rental.getId()).header(HttpHeaders.AUTHORIZATION, "Bearer " + borrowerAccess))
					.andExpect(status().isOk()).andExpect(jsonPath("$.data.counterpartPhone").value(org.hamcrest.Matchers.nullValue()));
			assertThat(jdbc.queryForObject("""
					SELECT COUNT(*) FROM rentals r JOIN clothes c ON c.id = r.clothing_id
					WHERE r.id = ? AND r.status = 'COMPLETED' AND r.owner_id = ? AND c.owner_id = ? AND c.deleted_at IS NOT NULL
					""", Integer.class, rental.getId(), owner.getId(), owner.getId())).isOne();
			assertDeleted(owner.getId());
		} finally {
			// 별도 트랜잭션에서 커밋한 거래와 옷만 외래 키 순서로 정리한다.
			jdbc.update("DELETE FROM rental_status_logs WHERE rental_id = ?", rental.getId());
			jdbc.update("DELETE FROM rentals WHERE id = ?", rental.getId());
			jdbc.update("DELETE FROM clothes WHERE id = ?", rental.getClothing().getId());
		}
	}

	private Rental completedRental(Long ownerId, Long borrowerId) {
		return new TransactionTemplate(transactionManager).execute(status -> {
			// 거래 이력 때문에 탈퇴 후에도 옷 행이 남는 사례를 만든다.
			Clothing clothing = Clothing.builder().owner(em.getReference(User.class, ownerId))
					.region(em.find(Region.class, 14)).title("재가입 셔츠").category(ClothingCategory.TOP)
					.size(ClothingSize.M).totalLength(new BigDecimal("60.0")).rentalFee(10000)
					.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN).build();
			em.persist(clothing);

			// 연락처 공개 기한이 아직 지나지 않은 어제 완료 거래로 준비한다.
			LocalDateTime now = LocalDateTime.now(clock);
			var start = now.toLocalDate().minusDays(4);
			Rental rental = Rental.request(clothing, em.getReference(User.class, borrowerId),
					new RentalPeriod(start, start.plusDays(2)), TradeMethod.DIRECT, now.minusDays(7));
			em.persist(rental);
			em.persist(rental.createdLog());
			em.persist(rental.accept(now.minusDays(7).plusHours(1)));
			em.persist(rental.handOver(now.minusDays(4)));
			em.persist(rental.receive(now.minusDays(4).plusHours(1)));
			em.persist(rental.returnItem(now.minusDays(2)));
			em.persist(rental.complete(now.minusDays(1)));
			return rental;
		});
	}

	@Test
	void rejoiningKeepsOldDevicesSignedOut() throws Exception {
		// 기존 동의 시각과 로그인 세션을 준비해 재가입 실패와 성공 시 상태를 비교한다.
		LocalDateTime previousAgreement = LocalDateTime.of(2020, 1, 1, 0, 0);
		User user = User.builder().kakaoId("24132").nickname("첫가입").phone("01012345678").build();
		user.recordRequiredAgreements(previousAgreement);
		users.saveAndFlush(user);
		var previousLogin = authenticatedLogin(24132);
		String beforeDeletion = previousLogin.path("accessToken").asString();
		assertThat(tokens.findByUserId(user.getId())).isPresent();

		// 세션 식별자가 없는 구형 토큰이 거절되는 상태에서 회원을 탈퇴 처리한다.
		var secret = io.jsonwebtoken.security.Keys.hmacShaKeyFor("test-secret-key-must-be-at-least-32-bytes-long!!"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		String legacyAccess = io.jsonwebtoken.Jwts.builder().subject(user.getId().toString()).claim("type", "access")
				.claim("role", "USER").expiration(new java.util.Date(System.currentTimeMillis() + 60000))
				.signWith(secret).compact();
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Bearer " + legacyAccess)).andExpect(status().isUnauthorized());
		withdraw(24132, beforeDeletion);

		// 재가입용 토큰이 새 회원을 가리키며 옛 기기 세션은 사라졌는지 확인한다.
		String signup = signupLogin(24132);
		Long newUserId = jwt.getMemberId(signup);
		assertThat(newUserId).isNotEqualTo(user.getId());
		assertThat(tokens.findByUserId(user.getId())).isEmpty();
		String bearer = "Bearer " + signup;

		// 각 필수 동의를 하나씩 거절하면 새 회원에게 프로필과 동의 시각, 세션이 생기지 않는다.
		for (boolean termsAgreed : List.of(false, true)) {
			mvc.perform(multipart(PROFILE).header("Authorization", bearer)
					.param("nickname", "재가입").param("phone", "01077778888")
					.param("termsAgreed", Boolean.toString(termsAgreed)).param("privacyAgreed", Boolean.toString(!termsAgreed)))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH_400_5"));
			assertRegistrationUnchanged(newUserId);
		}

		// 이전 계정의 동의 시각도 계속 비어 있어야 한다.
		User stillDeleted = users.findById(user.getId()).orElseThrow();
		assertThat(stillDeleted.getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(stillDeleted.getTermsAgreedAt()).isNull();
		assertThat(stillDeleted.getPrivacyAgreedAt()).isNull();

		// 같은 등록 토큰으로 두 동의를 보내면 새 회원에게만 동의 시각을 기록한다.
		var registered = mvc.perform(agreedProfileRequest().header("Authorization", bearer)
				.param("nickname", "재가입").param("phone", "01077778888")).andExpect(status().isOk())
				.andReturn().getResponse();
		User rejoined = users.findById(newUserId).orElseThrow();
		assertThat(rejoined.getStatus()).isEqualTo(UserStatus.ACTIVE);
		assertThat(rejoined.getTermsAgreedAt()).isAfter(previousAgreement).isEqualTo(rejoined.getPrivacyAgreedAt());
		assertThat(users.findById(user.getId()).orElseThrow().getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(tokens.findByUserId(user.getId())).isEmpty();

		// 이전 기기의 액세스 토큰은 계속 거절되고 재가입에서 받은 토큰만 사용할 수 있다.
		String newAccess = json.readTree(registered.getContentAsByteArray()).get("data").get("accessToken").asString();
		mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + beforeDeletion))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GLOBAL_401"));
		mvc.perform(post(REFRESH).header("Authorization", "Bearer " + previousLogin.path("refreshToken").asString()))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_3"));
		mvc.perform(get("/api/v1/clothes").header("Authorization", "Bearer " + legacyAccess)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + newAccess))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(newUserId.intValue()));
	}

	@Test
	void expiredSignupTokenCannotFinishProfile() throws Exception {
		User user = users.saveAndFlush(User.builder().kakaoId("24133").build());
		var secret = io.jsonwebtoken.security.Keys.hmacShaKeyFor("test-secret-key-must-be-at-least-32-bytes-long!!"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		String expired = io.jsonwebtoken.Jwts.builder().subject(user.getId().toString()).claim("type", "signup")
				.claim("registration", user.registrationContext()).expiration(new java.util.Date(1)).signWith(secret).compact();
		// 동의가 유효해도 만료된 토큰은 프로필이나 세션을 바꾸지 못한다.
		mvc.perform(agreedProfileRequest().header("Authorization", "Bearer " + expired)
				.param("nickname", "회원").param("phone", "01012345678")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("AUTH_401_2"));
		assertThat(users.findById(user.getId()).orElseThrow().isProfileComplete()).isFalse();
		assertThat(tokens.findByUserId(user.getId())).isEmpty();
	}

	@Test
	void sdkTokenMustBePresentUnexpiredAndIssuedToOurApp() throws Exception {
		submitToken(" ").andExpect(status().isBadRequest());
		when(kakao.getTokenInfo("wrong-app")).thenReturn(new KakaoTokenInfo(24190L, 12346L, 1800L));
		submitToken("wrong-app").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_401_1"));
		when(kakao.getTokenInfo("expired")).thenReturn(new KakaoTokenInfo(24190L, 12345L, 0L));
		submitToken("expired").andExpect(status().isUnauthorized());
		when(kakao.getTokenInfo("no-member")).thenReturn(new KakaoTokenInfo(null, 12345L, 3600L));
		submitToken("no-member").andExpect(status().isBadGateway());
		assertThat(users.findByKakaoId("24190")).isEmpty();
	}
}
