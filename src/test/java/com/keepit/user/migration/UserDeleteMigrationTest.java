package com.keepit.user.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
class UserDeleteMigrationTest {

	private static final int DUPLICATE_KEY = 1062;
	private static final int CHECK_VIOLATION = 3819;

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
	private static JdbcTemplate jdbc;
	private static Map<String, Object> activeBefore;
	private static Map<String, Object> deletedBefore;
	private static List<Tuple> migratedTasks;

	@BeforeAll
	static void migrateExistingUsers() {
		// 전용 DB를 V9까지 올리고 기본 지역과 다른 지역을 쓰는 두 회원을 준비한다.
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		Flyway.configure().dataSource(dataSource).target("9").load().migrate();
		jdbc = new JdbcTemplate(dataSource);
		jdbc.update("""
				INSERT INTO users (id, kakao_id, nickname, region_id, role, status, created_at, updated_at)
				VALUES (1, 'active-id', '활성회원', 1, 'USER', 'ACTIVE', NOW(6), NOW(6)),
				       (2, 'suspended-id', '정지회원', 25, 'USER', 'SUSPENDED', NOW(6), NOW(6))
				""");

		// 정리 범위가 활성 회원까지 넓어지면 감지할 수 있도록 프로필과 동의 시각도 채워 둔다.
		jdbc.update("""
				UPDATE users SET phone = 'active-phone', profile_image_key = 'profiles/active.jpg',
				    terms_agreed_at = NOW(6), privacy_agreed_at = NOW(6) WHERE id = 1
				""");
		activeBefore = jdbc.queryForMap("SELECT * FROM users WHERE id = 1");

		// V9에서는 탈퇴 후에도 식별 정보와 관리자 권한, 정지 이력, 동의 시각이 남을 수 있다.
		jdbc.update("""
				INSERT INTO users (id, kakao_id, nickname, phone, profile_image_key, region_id, role, status,
				    delete_reason, suspend_reason, suspended_at, suspended_until, terms_agreed_at, privacy_agreed_at,
				    deleted_at, created_at, updated_at)
				VALUES (3, 'legacy-id', '이전탈퇴회원', 'legacy-phone', 'profiles/legacy.jpg', 25, 'ADMIN', 'DELETED',
				    '이전 사유', '이전 정지', NOW(6) - INTERVAL 7 DAY, NOW(6) - INTERVAL 5 DAY,
				    NOW(6) - INTERVAL 10 DAY, NOW(6) - INTERVAL 10 DAY, NOW(6) - INTERVAL 1 DAY,
				    NOW(6) - INTERVAL 10 DAY, NOW(6) - INTERVAL 1 DAY)
				""");
		deletedBefore = jdbc.queryForMap("SELECT * FROM users WHERE id = 3");

		// 탈퇴 시각이 없는 행도 정리하되 사진 키가 NULL이거나 빈 문자열이면 삭제 작업을 만들지 않는다.
		jdbc.update("""
				INSERT INTO users (id, kakao_id, role, status, profile_image_key, deleted_at, created_at, updated_at)
				VALUES (4, 'undated-id', 'USER', 'DELETED', NULL, NULL, NOW(6), NOW(6)),
				       (5, 'empty-key-id', 'USER', 'DELETED', '', NOW(6), NOW(6), NOW(6))
				""");

		// 같은 파일은 한 번만 등록하고 대소문자가 다른 저장소 키는 별도로 보존해야 한다.
		jdbc.update("""
				INSERT INTO users (id, kakao_id, role, status, profile_image_key, created_at, updated_at)
				VALUES (6, 'duplicate-key-id', 'USER', 'DELETED', 'profiles/legacy.jpg', NOW(6), NOW(6)),
				       (7, 'case-key-id', 'USER', 'DELETED', 'profiles/Legacy.jpg', NOW(6), NOW(6))
				""");

		// 이후 버전의 변경이 검증에 섞이지 않도록 V10까지만 적용한다.
		var result = Flyway.configure().dataSource(dataSource).target("10").load().migrate();
		assertThat(result.targetSchemaVersion).isEqualTo("10");

		// 다른 테스트가 작업을 추가하기 전에 V10 적용 직후의 작업과 처리 가능 여부를 기록한다.
		migratedTasks = jdbc.query("""
				SELECT image_key, attempt_count, stopped_at IS NULL AND next_attempt_at <= NOW(6) AS due
				FROM file_deletion_tasks
				""", (row, index) -> tuple(row.getString("image_key"), row.getInt("attempt_count"), row.getBoolean("due")));
	}

	@Test
	@DisplayName("V10은 사진 키가 있는 기존 탈퇴 회원의 사진만 즉시 삭제할 작업으로 등록한다")
	void queuesOnlyLegacyDeletedUsersProfileImages() {
		// 활성 회원과 빈 키는 제외하고 탈퇴 회원의 서로 다른 키마다 첫 시도가 가능한 작업만 남긴다.
		assertThat(migratedTasks).containsExactlyInAnyOrder(
				tuple("profiles/legacy.jpg", 0, true), tuple("profiles/Legacy.jpg", 0, true));
	}

	@Test
	@DisplayName("V10은 기존 탈퇴 행의 개인정보와 관리자 권한만 정리하고 활성 회원은 그대로 둔다")
	void anonymizesLegacyDeletedUsersBeforeAddingChecks() {
		// 거래가 참조할 행과 실제 가입·탈퇴 시각을 보존하고 지역과 권한은 기본값으로 돌린다.
		var deleted = jdbc.queryForMap("SELECT * FROM users WHERE id = 3");
		assertThat(deleted).containsEntry("status", "DELETED").containsEntry("role", "USER")
				.containsEntry("region_id", 14)
				.containsEntry("created_at", deletedBefore.get("created_at"))
				.containsEntry("deleted_at", deletedBefore.get("deleted_at"));

		// 비식별 대상 컬럼은 마이그레이션 전에 실제로 값이 있었고 적용 후에는 모두 비어야 한다.
		for (String column : new String[] {"kakao_id", "nickname", "phone", "profile_image_key", "delete_reason",
				"suspend_reason", "suspended_at", "suspended_until", "terms_agreed_at", "privacy_agreed_at"}) {
			assertThat(deletedBefore.get(column)).as(column).isNotNull();
			assertThat(deleted).containsEntry(column, null);
		}

		// 탈퇴 시각은 선택 값이므로 알 수 없는 과거 시각을 마이그레이션 시각으로 대체하지 않는다.
		assertThat(jdbc.queryForMap("SELECT status, kakao_id, deleted_at FROM users WHERE id = 4"))
				.containsEntry("status", "DELETED").containsEntry("kakao_id", null).containsEntry("deleted_at", null);
		assertThat(jdbc.queryForMap("SELECT * FROM users WHERE id = 1")).isEqualTo(activeBefore);
	}

	@Test
	@DisplayName("V9의 활성·정지 회원은 카카오 ID와 닉네임, 지역을 그대로 유지한다")
	void preservesExistingUsers() {
		// 새 제약을 적용해도 기존 활성·정지 회원의 식별 정보와 지역이 유지되는지 확인한다.
		var users = jdbc.query("""
				SELECT id, status, kakao_id, nickname, region_id FROM users WHERE id IN (1, 2) ORDER BY id
				""", (row, index) -> tuple(row.getLong("id"), row.getString("status"), row.getString("kakao_id"),
				row.getString("nickname"), row.getInt("region_id")));
		assertThat(users).containsExactly(
				tuple(1L, "ACTIVE", "active-id", "활성회원", 1),
				tuple(2L, "SUSPENDED", "suspended-id", "정지회원", 25));
	}

	@Test
	@DisplayName("실제 카카오 ID는 중복될 수 없지만 탈퇴 회원 여러 명의 카카오 ID는 NULL일 수 있다")
	void keepsUniqueKakaoIdsAndAllowsMultipleDeletedUsers() {
		// 기존 회원과 카카오 ID만 겹치게 해 고유 제약이 유지되는지 확인한다.
		assertRejected(DUPLICATE_KEY, "uk_users_kakao_id", """
				INSERT INTO users (kakao_id, role, status, created_at, updated_at)
				VALUES ('active-id', 'USER', 'ACTIVE', NOW(6), NOW(6))
				""");

		// 개인 정보를 지운 두 회원을 한 번에 저장해 NULL끼리는 충돌하지 않는지 확인한다.
		assertThat(jdbc.update("""
				INSERT INTO users (kakao_id, role, status, deleted_at, created_at, updated_at)
				VALUES (NULL, 'USER', 'DELETED', NOW(6), NOW(6), NOW(6)),
				       (NULL, 'USER', 'DELETED', NOW(6), NOW(6), NOW(6))
				""")).isEqualTo(2);
	}

	@ParameterizedTest(name = "{0} 회원은 카카오 ID를 비울 수 없다")
	@ValueSource(strings = {"ACTIVE", "SUSPENDED"})
	void requiresKakaoIdUnlessDeleted(String status) {
		// 탈퇴 전에는 카카오 ID를 지울 수 없도록 상태별 제약을 검사한다.
		assertRejected(CHECK_VIOLATION, "ck_users_kakao_id_by_status",
				"UPDATE users SET kakao_id = NULL WHERE status = ?", status);
	}

	@Test
	@DisplayName("탈퇴 회원은 카카오 ID를 남길 수 없다")
	void rejectsDeletedUserWithKakaoId() {
		// 탈퇴 행에 카카오 ID가 남아 재가입을 막지 않도록 DB 제약을 확인한다.
		assertRejected(CHECK_VIOLATION, "ck_users_kakao_id_by_status", """
				INSERT INTO users (kakao_id, role, status, deleted_at, created_at, updated_at)
				VALUES ('deleted-id', 'USER', 'DELETED', NOW(6), NOW(6), NOW(6))
				""");
	}

	@ParameterizedTest(name = "탈퇴 회원에게 남길 수 없는 값 {0}")
	@ValueSource(strings = {
			"nickname = '남은닉네임'", "phone = '01012345678'", "profile_image_key = 'profile/old.jpg'",
			"terms_agreed_at = NOW(6)", "privacy_agreed_at = NOW(6)", "delete_reason = '탈퇴'",
			"suspend_reason = '정지'", "suspended_at = NOW(6)", "suspended_until = NOW(6)", "role = 'ADMIN'"
	})
	void rejectsPersonalDataAndPrivilegesOnDeletedUser(String assignment) {
		// 정상 탈퇴 행에 한 항목씩만 되살려 다른 조건이 누락된 검사를 가리지 않게 한다.
		jdbc.update("""
				INSERT INTO users (role, status, deleted_at, created_at, updated_at)
				VALUES ('USER', 'DELETED', NOW(6), NOW(6), NOW(6))
				""");
		assertRejected(CHECK_VIOLATION, "ck_users_deleted_personal_data",
				"UPDATE users SET " + assignment + " WHERE status = 'DELETED' ORDER BY id DESC LIMIT 1");
	}

	@Test
	@DisplayName("탈퇴 사유에는 회원과 시각을 남기지 않고 기타 사유만 최대 500자까지 직접 입력한다")
	void storesDatedReasonsWithoutUserIdAndAllowsDetailOnlyForEtc() {
		// 회원 ID나 시각으로 사유를 역추적할 수 없도록 컬럼과 날짜 타입을 확인한다.
		assertThat(jdbc.queryForList("""
				SELECT CONCAT(column_name, ':', column_type) FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'user_delete_reasons'
				""", String.class)).containsExactlyInAnyOrder(
				"id:bigint", "reason_code:varchar(50)", "reason_detail:varchar(500)", "deleted_on:date");

		// 기타 사유의 최대 길이와 입력 생략을 허용하되 일반 사유의 직접 입력은 거절한다.
		String insert = "INSERT INTO user_delete_reasons (reason_code, reason_detail, deleted_on) VALUES (?, ?, CURDATE())";
		String detail = "가".repeat(500);
		jdbc.update(insert, "ETC", detail);
		jdbc.update(insert, "ETC", null);
		jdbc.update(insert, "NO_DESIRED_CLOTHES", null);
		assertThat(jdbc.queryForObject("SELECT reason_detail FROM user_delete_reasons WHERE reason_detail IS NOT NULL",
				String.class)).isEqualTo(detail);
		assertRejected(CHECK_VIOLATION, "ck_user_delete_reasons_detail", insert, "NO_DESIRED_CLOTHES", "직접 입력");
	}

	@Test
	@DisplayName("파일 삭제 작업은 키의 대소문자를 구분하고 같은 키의 중복 등록을 막는다")
	void distinguishesFileKeysByCase() {
		String insert = """
				INSERT INTO file_deletion_tasks (image_key, next_attempt_at, created_at, updated_at)
				VALUES (?, NOW(6), NOW(6), NOW(6))
				""";
		jdbc.update(insert, "profile/A.jpg");
		jdbc.update(insert, "profile/a.jpg");
		assertRejected(DUPLICATE_KEY, "uk_file_deletion_tasks_image_key", insert, "profile/A.jpg");

		// V10이 등록한 작업을 제외하고 방금 추가한 두 키의 초기 상태만 확인한다.
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM file_deletion_tasks
				WHERE image_key IN ('profile/A.jpg', 'profile/a.jpg') AND attempt_count = 0 AND stopped_at IS NULL
				""", Integer.class)).isEqualTo(2);
	}

	@Test
	@DisplayName("파일 삭제 중단 시각은 nullable DATETIME(6)이고 재시도 인덱스는 중단 여부부터 조회한다")
	void indexesPendingTasksByRetryTimeAndId() {
		// 회원 식별자를 두지 않고 중단 시각을 마이크로초까지 보존한다.
		assertThat(jdbc.queryForList("""
				SELECT column_name FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'file_deletion_tasks'
				""", String.class)).containsExactlyInAnyOrder(
				"id", "image_key", "attempt_count", "next_attempt_at", "stopped_at", "created_at", "updated_at");
		assertThat(jdbc.queryForObject("""
				SELECT COUNT(*) FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'file_deletion_tasks' AND column_name = 'stopped_at'
				  AND data_type = 'datetime' AND datetime_precision = 6 AND is_nullable = 'YES'
				""", Integer.class)).isOne();

		// 중단 작업을 제외한 뒤 예정 시각과 ID 순으로 조회할 수 있어야 한다.
		assertThat(jdbc.queryForList("""
				SELECT column_name FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = 'file_deletion_tasks'
				  AND index_name = 'idx_file_deletion_tasks_next_attempt'
				ORDER BY seq_in_index
				""", String.class)).containsExactly("stopped_at", "next_attempt_at", "id");
	}

	private static void assertRejected(int errorCode, String constraint, String sql, Object... args) {
		// SQL 문법 오류나 다른 제약 위반이 의도한 실패로 통과하지 않게 한다.
		var failure = assertThrows(DataAccessException.class, () -> jdbc.update(sql, args));
		var cause = assertInstanceOf(SQLException.class, failure.getCause());
		assertThat(cause.getErrorCode()).isEqualTo(errorCode);
		assertThat(cause.getMessage()).contains(constraint);
	}
}
