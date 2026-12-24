package com.keepit.support;

import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 테스트 DB에 root 계정으로 붙는 JdbcTemplate을 만든다.
 * 테스트 컨테이너의 일반 계정은 binlog가 켜진 상태에서 트리거를 만들 수 없고 performance_schema 락 정보도 읽을 수 없어,
 * 이 두 가지만 root 연결로 실행한다. MySQLContainer는 root 비밀번호를 일반 계정 비밀번호와 같게 설정한다.
 */
public final class MySqlRootJdbc {

	private static final String ROOT_USER = "root";

	private MySqlRootJdbc() {
	}

	public static JdbcTemplate of(JdbcConnectionDetails connectionDetails) {
		// 같은 스키마 URL을 쓰므로 DATABASE()와 트리거 대상 테이블이 애플리케이션 연결과 같다.
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				connectionDetails.getJdbcUrl(), ROOT_USER, connectionDetails.getPassword());
		return new JdbcTemplate(dataSource);
	}

}
