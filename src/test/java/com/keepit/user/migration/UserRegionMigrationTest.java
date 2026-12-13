package com.keepit.user.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.keepit.TestcontainersConfiguration;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class UserRegionMigrationTest {

	private static final int BAD_NULL_ERROR = 1048;
	private static final int NO_REFERENCED_ROW_ERROR = 1452;

	@Test
	@DisplayName("기존 회원에는 기본 지역을 채우고 회원 지역의 NOT NULL과 외래 키를 적용한다")
	void migratesExistingUsersAndEnforcesRegionConstraints() throws SQLException {
		// 공용 컨테이너에 전용 스키마를 만들고 검증이 끝나면 컨텍스트를 닫아 삭제한다.
		try (var context = new AnnotationConfigApplicationContext(TestcontainersConfiguration.class)) {
			JdbcConnectionDetails details = context.getBean(JdbcConnectionDetails.class);
			var dataSource = new DriverManagerDataSource(details.getJdbcUrl(), details.getUsername(), details.getPassword());

			// V8까지만 적용한 스키마에 지역 정보가 없는 기존 회원을 준비한다.
			Flyway.configure().dataSource(dataSource).target("8").load().migrate();
			try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
				statement.executeUpdate("""
						INSERT INTO users (kakao_id, role, status, created_at, updated_at)
						VALUES ('existing-user', 'USER', 'ACTIVE', NOW(6), NOW(6))
						""");
			}

			// 최신 마이그레이션을 적용한 뒤 기존 회원에 서울 마포구의 ID가 채워졌는지 확인한다.
			Flyway.configure().dataSource(dataSource).load().migrate();
			try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
				try (ResultSet rows = statement.executeQuery("SELECT region_id FROM users WHERE kakao_id = 'existing-user'")) {
					assertThat(rows.next()).isTrue();
					assertThat(rows.getInt("region_id")).isEqualTo(14);
				}

				// 회원 추가와 수정에서 NULL은 NOT NULL 제약으로 거절되어야 한다.
				assertRegionRejected(statement, """
						INSERT INTO users (kakao_id, role, status, created_at, updated_at, region_id)
						VALUES ('null-region', 'USER', 'ACTIVE', NOW(6), NOW(6), NULL)
						""", BAD_NULL_ERROR);
				assertRegionRejected(statement,
						"UPDATE users SET region_id = NULL WHERE kakao_id = 'existing-user'", BAD_NULL_ERROR);

				// 회원 추가와 수정에서 존재하지 않는 지역 ID는 외래 키 제약으로 거절되어야 한다.
				assertRegionRejected(statement, """
						INSERT INTO users (kakao_id, role, status, created_at, updated_at, region_id)
						VALUES ('unknown-region', 'USER', 'ACTIVE', NOW(6), NOW(6), 999999)
						""", NO_REFERENCED_ROW_ERROR);
				assertRegionRejected(statement,
						"UPDATE users SET region_id = 999999 WHERE kakao_id = 'existing-user'", NO_REFERENCED_ROW_ERROR);
			}
		}
	}

	private static void assertRegionRejected(Statement statement, String sql, int errorCode) {
		var exception = assertThrows(SQLIntegrityConstraintViolationException.class, () -> statement.executeUpdate(sql));
		assertThat(exception.getErrorCode()).isEqualTo(errorCode);
	}
}
