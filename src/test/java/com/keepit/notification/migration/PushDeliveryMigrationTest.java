package com.keepit.notification.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
class PushDeliveryMigrationTest {

	private static final int DUPLICATE_KEY = 1062;
	private static final int CHECK_VIOLATION = 3819;

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
	private static JdbcTemplate jdbc;

	@BeforeAll
	static void migrateToV13() {
		// 전용 MySQL 스키마를 V11까지 올려 기존 운영 스키마에서 업그레이드하는 상황을 재현한다.
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		Flyway.configure().dataSource(dataSource).target("11").load().migrate();
		jdbc = new JdbcTemplate(dataSource);

		// 테스트끼리 삭제의 영향을 주고받지 않도록 기존 회원과 알림을 미리 준비한다.
		jdbc.update("""
				INSERT INTO users (id, kakao_id, role, status, created_at, updated_at)
				VALUES (1, 'push-user-1', 'USER', 'ACTIVE', NOW(6), NOW(6)),
				       (2, 'push-user-2', 'USER', 'ACTIVE', NOW(6), NOW(6))
				""");
		jdbc.update("""
				INSERT INTO notifications (id, user_id, type, created_at, updated_at)
				VALUES (1, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6)),
				       (2, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6)),
				       (3, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6)),
				       (4, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6)),
				       (5, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6)),
				       (6, 1, 'REQUEST_ARRIVED', NOW(6), NOW(6))
				""");

		// V13까지 적용하고 이후 마이그레이션은 섞지 않는다. 신고의 V12가 머지되면 여기서 함께 적용된다.
		var migration = Flyway.configure().dataSource(dataSource).target("13").load().migrate();
		assertThat(migration.targetSchemaVersion).as("V13 적용 버전").isEqualTo("13");
	}

	@Test
	@DisplayName("같은 토큰은 회원이 달라도 중복될 수 없고 대소문자가 다른 토큰은 별도로 저장된다")
	void enforcesTokenUniquenessAcrossUsersAndDistinguishesCase() {
		// 같은 토큰의 두 번째 등록은 다른 회원의 기기여도 고유 제약에 걸려야 한다.
		insertDevice(1, 1, "CaseToken");
		assertRejected(DUPLICATE_KEY, "uk_push_devices_token", () -> insertDevice(2, 2, "CaseToken"));

		// 대소문자만 다른 토큰은 별도의 행에 원문 그대로 보존한다.
		insertDevice(2, 1, "caseToken");
		assertThat(jdbc.queryForList("SELECT token FROM push_devices WHERE id IN (1, 2) ORDER BY id", String.class))
				.containsExactly("CaseToken", "caseToken");
	}

	@Test
	@DisplayName("2048자 ASCII 토큰을 끝까지 저장하고 마지막 글자가 다르면 별도 행으로 저장한다")
	void storesFullLengthAsciiTokens() {
		// 마지막 글자만 다른 경계값으로 잘림과 접두사 고유 인덱스를 함께 감지한다.
		String prefix = "a".repeat(2047);
		String firstToken = prefix + "b";
		String secondToken = prefix + "c";
		insertDevice(3, 1, firstToken);
		insertDevice(4, 1, secondToken);

		// 저장된 값을 읽어 두 토큰이 각각 2048자 원문 그대로인지 확인한다.
		assertThat(jdbc.queryForList("SELECT token FROM push_devices WHERE id IN (3, 4) ORDER BY id", String.class))
				.containsExactly(firstToken, secondToken);
	}

	@Test
	@DisplayName("알림과 기기의 조합이 같은 발송 작업만 중복 등록을 막는다")
	void rejectsOnlyDuplicateNotificationAndDevicePairs() {
		// 유효한 알림과 기기에 작업을 추가한 뒤 같은 조합으로 다시 등록해 고유 제약을 확인한다.
		insertDevice(5, 1, "pair-first-device");
		insertDevice(6, 1, "pair-second-device");
		insertTask(1, 5, 0);
		assertRejected(DUPLICATE_KEY, "uk_push_delivery_tasks_notification_device", () -> insertTask(1, 5, 0));

		// 알림이나 기기 중 하나만 같으면 별도 작업을 만들 수 있어야 한다.
		insertTask(1, 6, 0);
		insertTask(2, 5, 0);
	}

	@Test
	@DisplayName("기기를 삭제하면 해당 발송 작업도 삭제된다")
	void cascadesTaskDeletionFromDevice() {
		// 작업이 연결된 기기를 삭제해 외래 키의 연쇄 삭제를 확인한다.
		insertDevice(7, 1, "delete-device");
		insertTask(3, 7, 0);
		assertThat(jdbc.update("DELETE FROM push_devices WHERE id = 7")).isOne();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM push_delivery_tasks WHERE push_device_id = 7",
				Integer.class)).isZero();
	}

	@Test
	@DisplayName("알림을 삭제하면 해당 발송 작업도 삭제된다")
	void cascadesTaskDeletionFromNotification() {
		// 작업이 연결된 알림을 삭제해 외래 키의 연쇄 삭제를 확인한다.
		insertDevice(8, 1, "delete-notification");
		insertTask(4, 8, 0);
		assertThat(jdbc.update("DELETE FROM notifications WHERE id = 4")).isOne();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM push_delivery_tasks WHERE notification_id = 4",
				Integer.class)).isZero();
	}

	@Test
	@DisplayName("발송 작업만 삭제하면 알림과 기기는 남는다")
	void preservesNotificationAndDeviceAfterTaskDeletion() {
		// 작업을 실제로 삭제한 뒤 연결됐던 부모 행이 모두 남아 있는지 확인한다.
		insertDevice(9, 1, "delete-task");
		insertTask(5, 9, 0);
		assertThat(jdbc.update("DELETE FROM push_delivery_tasks WHERE notification_id = 5 AND push_device_id = 9"))
				.isOne();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE id = 5", Integer.class)).isOne();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM push_devices WHERE id = 9", Integer.class)).isOne();
	}

	@Test
	@DisplayName("발송 작업의 시도 횟수는 음수가 될 수 없다")
	void rejectsNegativeAttemptCount() {
		// 유효한 부모 행을 사용해 음수 시도 횟수만 CHECK 위반의 원인이 되게 한다.
		insertDevice(10, 1, "negative-attempt");
		assertRejected(CHECK_VIOLATION, "ck_push_delivery_tasks_attempt_count", () -> insertTask(6, 10, -1));
	}

	@Test
	@DisplayName("알림 목록 인덱스는 회원 ID와 알림 ID 순으로 구성된다")
	void indexesNotificationsByUserAndId() {
		// SHOW INDEX에서 목록 조회용 인덱스의 이름과 두 컬럼의 순서를 확인한다.
		var columns = jdbc.query("""
				SHOW INDEX FROM notifications WHERE Key_name = 'idx_notifications_user_id_id'
				""", (row, rowNumber) -> tuple(row.getInt("Seq_in_index"), row.getString("Column_name")));
		assertThat(columns).containsExactlyInAnyOrder(tuple(1, "user_id"), tuple(2, "id"));
	}

	private static void insertDevice(long id, long userId, String token) {
		// 기본 키를 고정해 각 테스트가 자체 기기만 조회하고 삭제할 수 있게 한다.
		assertThat(jdbc.update("""
				INSERT INTO push_devices (id, user_id, token, last_registered_at, created_at, updated_at)
				VALUES (?, ?, ?, NOW(6), NOW(6), NOW(6))
				""", id, userId, token)).isOne();
	}

	private static void insertTask(long notificationId, long deviceId, int attemptCount) {
		// 같은 INSERT로 정상 작업과 제약에 걸려야 할 작업을 등록한다.
		assertThat(jdbc.update("""
				INSERT INTO push_delivery_tasks
				    (notification_id, push_device_id, attempt_count, next_attempt_at, created_at, updated_at)
				VALUES (?, ?, ?, NOW(6), NOW(6), NOW(6))
				""", notificationId, deviceId, attemptCount)).isOne();
	}

	private static void assertRejected(int errorCode, String constraint, Executable insert) {
		// 다른 SQL 오류로 통과하지 않도록 MySQL 오류 번호와 제약 이름을 함께 확인한다.
		var failure = assertThrows(DataAccessException.class, insert);
		var cause = assertInstanceOf(SQLException.class, failure.getCause());
		assertThat(cause.getErrorCode()).isEqualTo(errorCode);
		assertThat(cause.getMessage()).contains(constraint);
	}
}
