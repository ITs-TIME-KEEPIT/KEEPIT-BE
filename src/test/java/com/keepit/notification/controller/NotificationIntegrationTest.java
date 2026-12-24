package com.keepit.notification.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.notification.repository.NotificationRepository;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "firebase.service-account-file=")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class NotificationIntegrationTest {

	private static final String PATH = "/api/v1/users/me/notifications";
	private static final String UNREAD_COUNT = PATH + "/unread";
	private static final String READ = PATH + "/{notificationId}/read";
	private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 23, 14, 30);
	private static final String INSERT_NOTIFICATION = """
			INSERT INTO notifications (user_id, rental_id, type, is_read, created_at, updated_at)
			VALUES (?, ?, ?, ?, ?, ?)
			""";

	@Autowired private MockMvc mvc;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JsonMapper json;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;

	private final List<Long> memberIds = new ArrayList<>();
	private User me;
	private User other;
	private String accessToken;
	private Long clothingId;
	private Long rentalId;

	@BeforeEach
	void setUp() {
		// 실제 JWT 필터와 소유권 조건을 검증할 수 있도록 두 회원과 로그인 세션을 준비한다.
		me = createMember("reader", "알림내회원", "01012345678");
		other = createMember("other", "알림상대회원", "01012345679");
		accessToken = members.login(me.getKakaoId()).accessToken();
	}

	@AfterEach
	void cleanUp() {
		// 이 테스트가 만든 행만 알림·대여·옷·세션·회원 순으로 정리한다.
		for (Long memberId : memberIds) {
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", memberId);
		}
		if (rentalId != null) {
			jdbc.update("DELETE FROM rentals WHERE id = ?", rentalId);
		}
		if (clothingId != null) {
			jdbc.update("DELETE FROM clothes WHERE id = ?", clothingId);
		}
		for (Long memberId : memberIds) {
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", memberId);
			jdbc.update("DELETE FROM users WHERE id = ?", memberId);
		}
	}

	@Test
	@DisplayName("알림 목록은 size 1, 50과 기본 20을 적용하고 ID 내림차순으로 반환한다")
	void returnsNewestFirstAndUsesRequestedOrDefaultSize() throws Exception {
		// 생성 시각이 같은 알림 51개를 만들어 같은 시각에서도 ID 순서가 유지되는지 확인한다.
		List<Long> expectedIds = new ArrayList<>();
		for (int index = 0; index < 51; index++) {
			expectedIds.add(addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false));
		}
		Collections.reverse(expectedIds);

		// 페이지의 실제 길이와 경계 ID를 비교해 생략 값과 최소·최대값을 확인한다.
		for (int size : List.of(1, 50)) {
			assertPage(list(null, size), expectedIds.subList(0, size), expectedIds.get(size - 1));
		}
		assertPage(list(null, null), expectedIds.subList(0, 20), expectedIds.get(19));
	}

	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({"size, 0", "size, 51", "cursor, 0", "cursor, -1", "cursor, abc"})
	@DisplayName("목록의 잘못된 size와 cursor는 GLOBAL_400_3을 반환한다")
	void rejectsInvalidListParameters(String parameter, String value) throws Exception {
		// 인증된 요청으로 값 범위 오류와 숫자 변환 오류를 확인한다.
		expectError(perform(get(PATH).param(parameter, value), accessToken), 400, "GLOBAL_400_3");
	}

	@Test
	@DisplayName("새 알림이 도중에 들어와도 커서로 이어 받은 목록에는 중복이나 누락이 없다")
	void continuesFromCursorWhenNewNotificationArrives() throws Exception {
		// 처음에는 본인 알림 다섯 개가 있고, 두 건씩 끊어서 첫 페이지를 조회한다.
		long first = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long second = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long third = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long fourth = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long fifth = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		JsonNode firstPage = list(null, 2);
		assertPage(firstPage, List.of(fifth, fourth), fourth);

		// 첫 응답에서 받은 커서를 사용해 새 알림이 생긴 뒤에도 원래 다음 페이지를 받는다.
		long newest = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		JsonNode secondPage = list(firstPage.path("nextCursor").asLong(), 2);
		assertPage(secondPage, List.of(third, second), second);
		assertPage(list(secondPage.path("nextCursor").asLong(), 2), List.of(first), null);

		// 커서 없이 다시 조회할 때는 새 알림부터 받을 수 있어야 한다.
		assertPage(list(null, 2), List.of(newest, fifth), fifth);
	}

	@Test
	@DisplayName("다른 회원의 알림 ID를 커서로 보내도 내 알림만 반환한다")
	void usesOtherMembersIdOnlyAsCursorBoundary() throws Exception {
		// 커서보다 작은 범위에 두 회원의 알림을 함께 넣고 커서 위에도 내 알림을 둔다.
		long visible = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		addNotification(other.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long foreignCursor = addNotification(other.getId(), null, "ADMIN_STATUS_CHANGED", false);
		addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);

		// 커서는 ID 범위만 정하며 결과의 소유권은 인증된 회원으로 유지한다.
		assertPage(list(foreignCursor, 20), List.of(visible), null);
	}

	@Test
	@DisplayName("대여가 없는 알림도 목록에 포함하고 정해진 필드만 반환하며 읽음 상태를 유지한다")
	void returnsExactListShapeIncludingNullRentalWithoutMarkingRead() throws Exception {
		// 대여 관련 알림 한 건과 rental_id가 NULL인 시스템 알림을 다른 읽음 상태로 준비한다.
		long linkedRentalId = addRental();
		long rentalNotification = addNotification(me.getId(), linkedRentalId, "ACCEPTED", true);
		long systemNotification = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);

		// 목록 본문 전체를 비교해 FE에 필요한 필드와 명시적인 null만 제공하는지 확인한다.
		JsonNode data = list(null, null);
		assertThat(data).isEqualTo(json.readTree("""
				{
				  "content": [
				    {"notificationId": %d, "type": "ADMIN_STATUS_CHANGED", "rentalId": null, "read": false,
				     "createdAt": "2026-12-23T14:30:00"},
				    {"notificationId": %d, "type": "ACCEPTED", "rentalId": %d, "read": true,
				     "createdAt": "2026-12-23T14:30:00"}
				  ],
				  "nextCursor": null,
				  "hasNext": false
				}
				""".formatted(systemNotification, rentalNotification, linkedRentalId)));

		// 조회 직후 DB를 읽어 목록 표시가 읽음 처리로 이어지지 않는지 확인한다.
		assertThat(isRead(systemNotification)).isFalse();
		assertThat(isRead(rentalNotification)).isTrue();
	}

	@Test
	@DisplayName("안 읽은 개수는 로그인한 회원의 안 읽은 알림만 센다")
	void countsOnlyMyUnreadNotifications() throws Exception {
		// 본인 알림이 없을 때와 읽음·안 읽음 내역이 섞인 뒤를 확인한다.
		addNotification(other.getId(), null, "ADMIN_STATUS_CHANGED", false);
		assertUnreadCount(0);
		addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", true);
		addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		assertUnreadCount(2);
	}

	@Test
	@DisplayName("본인 알림을 두 번 읽음 처리해도 안 읽은 개수는 한 번만 줄어든다")
	void marksMyNotificationReadIdempotently() throws Exception {
		// 읽음 처리할 알림과 건드리지 않을 알림을 각각 준비한다.
		long target = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		long remaining = addNotification(me.getId(), null, "ADMIN_STATUS_CHANGED", false);
		assertUnreadCount(2);

		// 같은 요청을 두 번 보내 모두 성공하고 첫 요청 이후에만 개수가 줄어드는지 확인한다.
		for (int attempt = 0; attempt < 2; attempt++) {
			perform(patch(READ, target), accessToken)
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.success").value(true))
					.andExpect(jsonPath("$.code").value("SUCCESS_200"))
					.andExpect(jsonPath("$.data").hasJsonPath())
					.andExpect(jsonPath("$.data").value(nullValue()));
			assertUnreadCount(1);
			assertThat(isRead(target)).isTrue();
			assertThat(isRead(remaining)).isFalse();
		}
	}

	@Test
	@DisplayName("다른 회원의 알림과 없는 알림을 읽음 처리하면 같은 NOTIFICATION_404_1을 반환한다")
	void hidesWhetherForeignNotificationExists() throws Exception {
		// 두 요청에 같은 오류 코드와 메시지를 반환해 알림 존재 여부를 드러내지 않는다.
		long foreign = addNotification(other.getId(), null, "ADMIN_STATUS_CHANGED", false);
		for (long target : List.of(foreign, Long.MAX_VALUE)) {
			expectError(perform(patch(READ, target), accessToken), 404, "NOTIFICATION_404_1")
					.andExpect(jsonPath("$.message").value("알림을 찾을 수 없습니다."));
		}
		assertThat(isRead(foreign)).isFalse();
	}

	@ParameterizedTest(name = "notificationId={0}")
	@ValueSource(strings = {"0", "-1", "abc"})
	@DisplayName("읽음 처리의 잘못된 notificationId는 GLOBAL_400_3을 반환한다")
	void rejectsInvalidReadId(String notificationId) throws Exception {
		// 값 범위와 타입이 잘못된 경로 변수를 같은 공통 오류로 처리한다.
		expectError(perform(patch(READ, notificationId), accessToken), 400, "GLOBAL_400_3");
	}

	@Test
	@DisplayName("세 알림함 API는 인증되지 않은 요청에 GLOBAL_401을 반환한다")
	void requiresAuthenticationForAllEndpoints() throws Exception {
		assertAccessError(null, 401, "GLOBAL_401");
	}

	@Test
	@DisplayName("세 알림함 API는 로그인 후 정지된 회원에게 AUTH_403_1을 반환한다")
	void rejectsSuspendedMemberForAllEndpoints() throws Exception {
		// 유효한 세션을 유지한 채 상태를 바꿔 요청 시점의 정지 여부를 검증한다.
		jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", me.getId());
		assertAccessError(accessToken, 403, "AUTH_403_1");
	}

	@Test
	@DisplayName("세 알림함 API는 프로필 미완료 회원의 가입 토큰에 AUTH_403_2를 반환한다")
	void requiresCompletedProfileForAllEndpoints() throws Exception {
		// 실제 로그인 흐름에서 가입 토큰을 받은 회원은 알림함에 접근할 수 없다.
		User incomplete = createMember("incomplete", null, null);
		String signupToken = members.login(incomplete.getKakaoId()).signupToken();
		assertAccessError(signupToken, 403, "AUTH_403_2");
	}

	@Test
	@DisplayName("알림 목록의 첫 페이지와 커서 페이지 SQL이 회원 ID·알림 ID 인덱스를 사용한다")
	void bothListQueriesUseUserIdAndIdIndex() {
		// 다른 회원의 알림을 사이에 충분히 섞어 PK 역순 스캔보다 회원별 범위 스캔이 유리하게 만든다.
		List<Object[]> rows = new ArrayList<>();
		for (int index = 0; index < 2048; index++) {
			long memberId = index % 32 == 0 ? me.getId() : other.getId();
			rows.add(new Object[]{memberId, null, "ADMIN_STATUS_CHANGED", false, CREATED_AT, CREATED_AT});
		}
		jdbc.batchUpdate(INSERT_NOTIFICATION, rows);
		jdbc.queryForList("ANALYZE TABLE notifications");
		Long cursor = jdbc.queryForObject("""
				SELECT id FROM notifications WHERE user_id = ? ORDER BY id DESC LIMIT 1 OFFSET 19
				""", Long.class, me.getId());

		// 실제 조회 SQL을 그대로 사용하고 Slice가 20건 조회 시 적용하는 LIMIT 21만 추가한다.
		var explain = new NamedParameterJdbcTemplate(jdbc);
		var firstPagePlan = explain.queryForMap("EXPLAIN FORMAT=TRADITIONAL " + NotificationRepository.FIRST_PAGE_SQL
				+ "LIMIT 21", Map.of("userId", me.getId()));
		var cursorPagePlan = explain.queryForMap("EXPLAIN FORMAT=TRADITIONAL " + NotificationRepository.CURSOR_PAGE_SQL
				+ "LIMIT 21", Map.of("userId", me.getId(), "cursor", cursor));

		// 두 쿼리 모두 회원별 목록 인덱스를 선택하고 별도의 정렬을 하지 않아야 한다.
		assertThat(firstPagePlan.get("key")).as("첫 페이지에서 선택한 인덱스").isEqualTo("idx_notifications_user_id_id");
		assertThat(String.valueOf(firstPagePlan.get("Extra"))).as("첫 페이지의 정렬 정보").doesNotContain("Using filesort");
		assertThat(cursorPagePlan.get("key")).as("커서 페이지에서 선택한 인덱스").isEqualTo("idx_notifications_user_id_id");
		assertThat(String.valueOf(cursorPagePlan.get("Extra"))).as("커서 페이지의 정렬 정보").doesNotContain("Using filesort");
	}

	private JsonNode list(Long cursor, Integer size) throws Exception {
		// 파라미터를 생략한 요청과 커서·크기를 지정한 요청을 같은 HTTP 경로로 보낸다.
		var request = get(PATH);
		if (cursor != null) {
			request.param("cursor", cursor.toString());
		}
		if (size != null) {
			request.param("size", size.toString());
		}
		byte[] response = perform(request, accessToken).andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andReturn().getResponse().getContentAsByteArray();
		return json.readTree(response).path("data");
	}

	private void assertPage(JsonNode data, List<Long> expectedIds, Long expectedCursor) {
		// 순서까지 비교하고 마지막 묶음의 커서가 응답에 명시된 null인지 확인한다.
		assertThat(data.path("content").isArray()).isTrue();
		List<Long> actualIds = new ArrayList<>();
		for (JsonNode item : data.path("content")) {
			actualIds.add(item.path("notificationId").asLong());
		}
		assertThat(actualIds).containsExactlyElementsOf(expectedIds);
		assertThat(data.path("hasNext").isBoolean()).isTrue();
		assertThat(data.path("hasNext").asBoolean()).isEqualTo(expectedCursor != null);
		if (expectedCursor == null) {
			assertThat(data.path("nextCursor").isNull()).isTrue();
		} else {
			assertThat(data.path("nextCursor").asLong()).isEqualTo(expectedCursor);
		}
	}

	private void assertUnreadCount(int expected) throws Exception {
		perform(get(UNREAD_COUNT), accessToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.unreadCount").value(expected));
	}

	private void assertAccessError(String credential, int httpStatus, String code) throws Exception {
		// 목록·개수·읽음 처리 모두 기존 보안 필터의 응답 계약을 따른다.
		for (var request : List.of(get(PATH), get(UNREAD_COUNT), patch(READ, 1))) {
			expectError(perform(request, credential), httpStatus, code);
		}
	}

	private ResultActions expectError(ResultActions result, int httpStatus, String code) throws Exception {
		return result.andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value(code));
	}

	private ResultActions perform(MockHttpServletRequestBuilder request, String credential) throws Exception {
		if (credential != null) {
			request.header(HttpHeaders.AUTHORIZATION, "Bearer " + credential);
		}
		return mvc.perform(request);
	}

	private User createMember(String key, String nickname, String phone) {
		User member = users.saveAndFlush(User.builder().kakaoId("notification-inbox-" + key)
				.nickname(nickname).phone(phone).build());
		memberIds.add(member.getId());
		return member;
	}

	private long addNotification(Long memberId, Long relatedRentalId, String type, boolean read) {
		return insert(INSERT_NOTIFICATION, memberId, relatedRentalId, type, read, CREATED_AT, CREATED_AT);
	}

	private boolean isRead(long notificationId) {
		return jdbc.queryForObject("SELECT is_read FROM notifications WHERE id = ?", Boolean.class, notificationId);
	}

	private long addRental() {
		// 실제 FK가 있는 응답도 검증할 수 있도록 옷과 대여를 JDBC로 준비한다.
		clothingId = insert("""
				INSERT INTO clothes (owner_id, region_id, title, category, size, rental_fee,
				    laundry_by, laundry_method, status, created_at, updated_at)
				VALUES (?, 14, '알림 테스트 셔츠', 'TOP', 'M', 10000,
				        'BORROWER', 'DRY_CLEAN', 'AVAILABLE', NOW(6), NOW(6))
				""", other.getId());
		rentalId = insert("""
				INSERT INTO rentals (clothing_id, owner_id, borrower_id, start_date, end_date, trade_method,
				    applied_rental_fee, applied_laundry_by, applied_laundry_method, status, rules_agreed_at,
				    requested_at, expires_at, accepted_at, created_at, updated_at)
				VALUES (?, ?, ?, '2026-12-26', '2026-12-27', 'DIRECT', 10000, 'BORROWER', 'DRY_CLEAN', 'ACCEPTED',
				        ?, ?, ?, ?, NOW(6), NOW(6))
				""", clothingId, other.getId(), me.getId(), CREATED_AT, CREATED_AT, CREATED_AT.plusHours(24), CREATED_AT);
		return rentalId;
	}

	private long insert(String sql, Object... values) {
		// 생성된 ID를 바로 사용해 자동 증가 값이나 다른 테스트의 실행 순서에 의존하지 않는다.
		GeneratedKeyHolder keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int index = 0; index < values.length; index++) {
				statement.setObject(index + 1, values[index]);
			}
			return statement;
		}, keys);
		return keys.getKey().longValue();
	}
}
