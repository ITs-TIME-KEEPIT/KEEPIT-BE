package com.keepit.notification.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.config.ClockConfig;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "firebase.service-account-file=")
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, PushDeviceIntegrationTest.TestClockConfiguration.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PushDeviceIntegrationTest {

	private static final String PATH = "/api/v1/users/me/tokens";
	private static final String LOGOUT = "/api/v1/auth/logout";
	private static final String INVALID_TOKEN = "NOTIFICATION_400_1";

	@Autowired private MockMvc mvc;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JsonMapper json;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private AtomicReference<Instant> registrationTime;

	private final List<Long> memberIds = new ArrayList<>();

	@BeforeEach
	void resetClock() {
		// 테스트마다 같은 정밀도의 시각에서 시작해 재등록 시각만 결정적으로 바꾼다.
		registrationTime.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
	}

	@AfterEach
	void cleanUp() {
		// 이 테스트가 만든 기기와 알림을 지우면 작업은 FK로 함께 삭제된다.
		for (Long memberId : memberIds) {
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM users WHERE id = ?", memberId);
		}
	}

	@Test
	@DisplayName("키 없는 환경에서도 원문을 저장하고 같은 기기의 재등록 시 기존 행과 생성 시각을 유지한다")
	void registersAndRefreshesExistingDevice(CapturedOutput output) throws Exception {
		// 실제 로그인 세션으로 2048자 토큰을 보내 최초 등록과 응답의 토큰 비노출을 확인한다.
		User member = createMember("register");
		String access = login(member);
		String token = "FCM-Private-Success-" + "a".repeat(2028);
		assertThat(token).hasSize(2048);
		assertRegistered(register(access, token), token);
		var first = storedDevice(token);
		assertThat(first.userId()).isEqualTo(member.getId());
		assertThat(first.lastRegisteredAt()).isEqualTo(currentTime());
		assertThat(first.createdAt()).isEqualTo(currentTime());
		assertThat(first.updatedAt()).isEqualTo(currentTime());
		assertThat(storedTokens(member.getId())).containsExactly(token);

		// 시각을 바꿔 다시 등록해 같은 행의 등록·수정 시각만 갱신되는지 확인한다.
		registrationTime.updateAndGet(time -> time.plusSeconds(2));
		assertRegistered(register(access, token), token);
		var second = storedDevice(token);
		assertThat(second.id()).isEqualTo(first.id());
		assertThat(second.userId()).isEqualTo(first.userId());
		assertThat(second.createdAt()).isEqualTo(first.createdAt());
		assertThat(second.lastRegisteredAt()).isEqualTo(currentTime()).isAfter(first.lastRegisteredAt());
		assertThat(second.updatedAt()).isEqualTo(currentTime()).isAfter(first.updatedAt());
		assertThat(storedTokens(member.getId())).containsExactly(token);
		assertThat(output.getAll()).doesNotContain("FCM-Private-Success-");
	}

	@Test
	@DisplayName("같은 회원의 서로 다른 토큰은 대소문자를 포함해 별도 기기로 남는다")
	void keepsMultipleTokensForOneMember(CapturedOutput output) throws Exception {
		// 길이 하한과 대소문자 구분을 확인하고 뒤에 등록한 기기가 기존 기기를 교체하지 않게 한다.
		User member = createMember("multiple");
		String access = login(member);
		assertRegistered(register(access, "~"), "~");
		assertRegistered(register(access, "Fcm-Keep-Case"), "Fcm-Keep-Case");
		assertRegistered(register(access, "fcm-Keep-Case"), "fcm-Keep-Case");
		assertThat(storedTokens(member.getId())).containsExactlyInAnyOrder("~", "Fcm-Keep-Case", "fcm-Keep-Case");
		assertThat(output.getAll()).doesNotContain("Fcm-Keep-Case", "fcm-Keep-Case");
	}

	@Test
	@DisplayName("A에서 B로 기기를 옮기면 A의 대기·중단 작업이 삭제되고 A로 돌아와도 되살아나지 않는다")
	void transfersDeviceAndDeletesPreviousOwnersTasks() throws Exception {
		// A의 기기와 대기·중단 작업을 만들고 삭제 범위를 확인할 다른 기기의 작업도 준비한다.
		User first = createMember("transfer-a");
		User second = createMember("transfer-b");
		String firstAccess = login(first);
		String secondAccess = login(second);
		String token = "Fcm-Transfer";
		assertRegistered(register(firstAccess, token), token);
		assertRegistered(register(firstAccess, "Fcm-Stays-With-A"), "Fcm-Stays-With-A");
		long deviceId = storedDevice(token).id();
		long pending = storeNotification(first.getId());
		long stopped = storeNotification(first.getId());
		storeTask(pending, deviceId, null);
		storeTask(stopped, deviceId, currentTime());
		long otherDevice = storedDevice("Fcm-Stays-With-A").id();
		storeTask(pending, otherDevice, null);
		assertThat(taskNotificationIds(deviceId)).containsExactlyInAnyOrder(pending, stopped);

		// B에게 소유권을 넘겨 같은 기기 행만 남고 A의 해당 기기 작업이 사라지는지 확인한다.
		assertRegistered(register(secondAccess, token), token);
		assertThat(storedDevice(token).id()).isEqualTo(deviceId);
		assertThat(storedDevice(token).userId()).isEqualTo(second.getId());
		assertThat(taskNotificationIds(deviceId)).isEmpty();
		assertThat(taskNotificationIds(otherDevice)).containsExactly(pending);

		// B의 작업을 만든 뒤 A로 돌아와도 이전 계정들의 작업은 남아 있지 않아야 한다.
		long secondNotification = storeNotification(second.getId());
		storeTask(secondNotification, deviceId, null);
		assertThat(taskNotificationIds(deviceId)).containsExactly(secondNotification);
		assertRegistered(register(firstAccess, token), token);
		assertThat(storedDevice(token).id()).isEqualTo(deviceId);
		assertThat(storedDevice(token).userId()).isEqualTo(first.getId());
		assertThat(taskNotificationIds(deviceId)).isEmpty();
		assertThat(taskNotificationIds(otherDevice)).containsExactly(pending);
		assertThat(jdbc.queryForList("SELECT id FROM notifications WHERE user_id IN (?, ?)", Long.class,
				first.getId(), second.getId())).containsExactlyInAnyOrder(pending, stopped, secondNotification);
	}

	@Test
	@DisplayName("인증 정보 없이 등록하면 401을 반환한다")
	void rejectsUnauthenticatedRegistration() throws Exception {
		// 유효한 본문만 보내고 JWT가 없을 때 보안 필터가 거절하는지 확인한다.
		expectError(send(null, "{\"token\":\"Fcm-No-Session\"}"), 401, "GLOBAL_401");
	}

	@Test
	@DisplayName("로그아웃으로 종료된 세션의 토큰은 401을 반환한다")
	void rejectsRegistrationFromLoggedOutSession() throws Exception {
		// 실제 로그아웃을 완료한 뒤 이전 액세스 토큰으로 등록해도 기기가 생기지 않는다.
		User member = createMember("logged-out");
		String access = login(member);
		mvc.perform(post(LOGOUT).header(HttpHeaders.AUTHORIZATION, "Bearer " + access)).andExpect(status().isOk());
		expectError(register(access, "Fcm-Logged-Out"), 401, "GLOBAL_401");
		assertThat(storedTokens(member.getId())).isEmpty();
	}

	@Test
	@DisplayName("로그인한 회원이 정지되면 기기 등록은 AUTH_403_1을 반환한다")
	void rejectsSuspendedMember() throws Exception {
		// 유효한 세션 발급 후 DB 상태를 바꿔 요청 시점의 회원 상태를 검사하는지 확인한다.
		User member = createMember("suspended");
		String access = login(member);
		jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", member.getId());
		expectError(register(access, "Fcm-Suspended"), 403, "AUTH_403_1");
		assertThat(storedTokens(member.getId())).isEmpty();
	}

	@Test
	@DisplayName("프로필을 완료하지 않은 회원의 가입 토큰에는 AUTH_403_2를 반환한다")
	void rejectsIncompleteProfile() throws Exception {
		// 필수 프로필 값이 없는 회원에게 기존 로그인 흐름으로 가입 토큰을 발급한다.
		User member = users.saveAndFlush(User.builder().kakaoId("push-device-incomplete").build());
		memberIds.add(member.getId());
		String signup = members.login(member.getKakaoId()).signupToken();
		expectError(register(signup, "Fcm-Incomplete"), 403, "AUTH_403_2");
		assertThat(storedTokens(member.getId())).isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidBodies")
	void rejectsInvalidTokenWithoutLeakingInput(String label, String body, String code, String marker,
			CapturedOutput output) throws Exception {
		// 유효한 세션으로 잘못된 본문을 보내 토큰 검증과 JSON 타입 오류의 응답 코드를 구분한다.
		User member = createMember("invalid");
		String response = expectError(send(login(member), body), 400, code);
		assertThat(storedTokens(member.getId())).isEmpty();

		// 이스케이프 방식과 관계없이 원문을 식별할 수 있는 문자열이 응답과 로그에 없어야 한다.
		if (marker != null) {
			assertThat(response).doesNotContain(marker);
			assertThat(output.getAll()).doesNotContain(marker);
		}
	}

	private static Stream<Arguments> invalidBodies() {
		// 숫자는 문자열로 강제 변환하지 않고 잘못된 JSON 필드 타입으로 거절한다.
		return Stream.of(
				arguments("토큰 누락", "{}", INVALID_TOKEN, null),
				arguments("토큰 null", "{\"token\":null}", INVALID_TOKEN, null),
				arguments("빈 문자열", "{\"token\":\"\"}", INVALID_TOKEN, null),
				arguments("앞뒤 공백", "{\"token\":\" Fcm-Private-Padded \"}", INVALID_TOKEN, "Fcm-Private-Padded"),
				arguments("중간 공백", "{\"token\":\"Fcm-Private-Space Value\"}", INVALID_TOKEN, "Fcm-Private-Space"),
				arguments("제어 문자", "{\"token\":\"Fcm-Private-Control\\u007F\"}", INVALID_TOKEN, "Fcm-Private-Control"),
				arguments("비ASCII", "{\"token\":\"Fcm-Private-Unicode한\"}", INVALID_TOKEN, "Fcm-Private-Unicode"),
				arguments("숫자 타입", "{\"token\":792648153}", "GLOBAL_400_2", "792648153"),
				arguments("2049자", "{\"token\":\"Fcm-Private-TooLong-" + "x".repeat(2029) + "\"}",
						INVALID_TOKEN, "Fcm-Private-TooLong-"));
	}

	private User createMember(String key) {
		// 기존 로그인 흐름에서 일반 액세스 토큰을 받을 수 있도록 필수 프로필을 채운다.
		User member = users.saveAndFlush(User.builder().kakaoId("push-device-" + key)
				.nickname("기기-" + key).phone("01012345678").build());
		memberIds.add(member.getId());
		return member;
	}

	private String login(User member) {
		// 카카오 외부 호출 없이 기존 회원 로그인 서비스가 실제 세션과 JWT를 발급한다.
		return members.login(member.getKakaoId()).accessToken();
	}

	private ResultActions register(String access, String token) throws Exception {
		// 프로덕션 요청 DTO에 의존하지 않고 HTTP 계약대로 JSON을 보낸다.
		return send(access, json.writeValueAsString(Map.of("token", token)));
	}

	private ResultActions send(String access, String body) throws Exception {
		var request = put(PATH).contentType(MediaType.APPLICATION_JSON).content(body);
		if (access != null) {
			request.header(HttpHeaders.AUTHORIZATION, "Bearer " + access);
		}
		return mvc.perform(request);
	}

	private void assertRegistered(ResultActions result, String token) throws Exception {
		// 성공 응답의 형식과 null 데이터, 원본 토큰이 응답에 없는지를 확인한다.
		String response = result.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data").hasJsonPath())
				.andExpect(jsonPath("$.data").value(nullValue()))
				.andReturn().getResponse().getContentAsString(UTF_8);
		assertThat(response).doesNotContain(token);
	}

	private String expectError(ResultActions result, int httpStatus, String code) throws Exception {
		return result.andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value(code))
				.andReturn().getResponse().getContentAsString(UTF_8);
	}

	private List<String> storedTokens(long memberId) {
		return jdbc.queryForList("SELECT token FROM push_devices WHERE user_id = ?", String.class, memberId);
	}

	private DeviceRow storedDevice(String token) {
		// API가 반환하지 않는 기기 ID와 시각은 실제 DB 행을 조회한다.
		return jdbc.queryForObject("""
				SELECT id, user_id, last_registered_at, created_at, updated_at FROM push_devices WHERE token = ?
				""", (row, index) -> new DeviceRow(row.getLong("id"), row.getLong("user_id"),
				row.getObject("last_registered_at", LocalDateTime.class), row.getObject("created_at", LocalDateTime.class),
				row.getObject("updated_at", LocalDateTime.class)), token);
	}

	private long storeNotification(long memberId) {
		// 알림 생성 기능과 독립적으로 발송 작업이 참조할 알림을 준비한다.
		jdbc.update("""
				INSERT INTO notifications (user_id, type, created_at, updated_at)
				VALUES (?, 'REQUEST_ARRIVED', NOW(6), NOW(6))
				""", memberId);
		return jdbc.queryForObject("SELECT id FROM notifications WHERE user_id = ? ORDER BY id DESC LIMIT 1",
				Long.class, memberId);
	}

	private void storeTask(long notificationId, long deviceId, LocalDateTime stoppedAt) {
		// 중단 시각의 유무로 이전 소유자의 대기 작업과 중단 작업을 각각 구성한다.
		jdbc.update("""
				INSERT INTO push_delivery_tasks
				    (notification_id, push_device_id, next_attempt_at, stopped_at, created_at, updated_at)
				VALUES (?, ?, NOW(6), ?, NOW(6), NOW(6))
				""", notificationId, deviceId, stoppedAt);
	}

	private List<Long> taskNotificationIds(long deviceId) {
		return jdbc.queryForList("SELECT notification_id FROM push_delivery_tasks WHERE push_device_id = ?",
				Long.class, deviceId);
	}

	private LocalDateTime currentTime() {
		return LocalDateTime.ofInstant(registrationTime.get(), ClockConfig.SEOUL);
	}

	private record DeviceRow(long id, long userId, LocalDateTime lastRegisteredAt, LocalDateTime createdAt,
			LocalDateTime updatedAt) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestClockConfiguration {

		@Bean
		AtomicReference<Instant> registrationTime() {
			return new AtomicReference<>(Instant.now());
		}

		@Bean
		@Primary
		Clock registrationClock(AtomicReference<Instant> registrationTime) {
			// 대기 없이 등록 시각을 바꿀 수 있도록 서비스의 Clock만 테스트 시각에 연결한다.
			InstantSource timeSource = registrationTime::get;
			return timeSource.withZone(ClockConfig.SEOUL);
		}
	}
}
