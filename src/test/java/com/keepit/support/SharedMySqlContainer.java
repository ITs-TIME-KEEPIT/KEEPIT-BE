package com.keepit.support;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트 JVM 전체가 함께 쓰는 MySQL 8.4 컨테이너.
 * 컨테이너는 하나만 띄우고 호출할 때마다 빈 DB를 새로 만들어, 스프링 컨텍스트나 마이그레이션 테스트끼리 데이터가 섞이지 않게 한다.
 */
public final class SharedMySqlContainer {

	private static final String ROOT_USER = "root";

	// 캐시된 컨텍스트(최대 32개)가 커넥션 풀(기본 10개)을 계속 열어 두므로 기본값 151보다 크게 잡는다.
	private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
			.withCommand("--max-connections=500");

	private static final AtomicInteger DATABASE_SEQUENCE = new AtomicInteger();

	private SharedMySqlContainer() {
	}

	/** 공유 컨테이너에 빈 DB를 하나 만들고 그 DB의 접속 정보를 돌려준다. */
	public static JdbcConnectionDetails createDatabase() {
		// 이미 떠 있으면 start()는 아무 일도 하지 않는다. 종료는 테스트 JVM이 끝날 때 Testcontainers(Ryuk)가 맡는다.
		synchronized (MYSQL) {
			MYSQL.start();
		}

		// 일반 계정은 DB를 만들 수 없어 root로 만들고 권한을 준다. root 비밀번호는 일반 계정과 같다.
		String database = "keepit_test_" + DATABASE_SEQUENCE.incrementAndGet();
		JdbcTemplate rootJdbc = new JdbcTemplate(
				new DriverManagerDataSource(MYSQL.getJdbcUrl(), ROOT_USER, MYSQL.getPassword()));
		rootJdbc.execute("CREATE DATABASE " + database);
		rootJdbc.execute("GRANT ALL PRIVILEGES ON " + database + ".* TO '" + MYSQL.getUsername() + "'@'%'");

		// 컨테이너 기본 DB 이름만 새 DB로 바꾸고 드라이버 옵션은 유지한다.
		String jdbcUrl = MYSQL.getJdbcUrl().replaceFirst("/" + MYSQL.getDatabaseName() + "(?=\\?|$)", "/" + database);
		return new DatabaseConnectionDetails(jdbcUrl, MYSQL.getUsername(), MYSQL.getPassword());
	}

	private record DatabaseConnectionDetails(String jdbcUrl, String username, String password)
			implements JdbcConnectionDetails {

		@Override
		public String getJdbcUrl() {
			return jdbcUrl;
		}

		@Override
		public String getUsername() {
			return username;
		}

		@Override
		public String getPassword() {
			return password;
		}

	}

}
