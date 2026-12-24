package com.keepit;

import com.keepit.support.SharedMySqlContainer;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * 테스트용 MySQL 8.4 연결. 컨테이너는 모든 테스트가 함께 쓰고, DB는 스프링 컨텍스트마다 따로 만든다.
 * 도메인 패키지의 DB 테스트에서도 @Import 할 수 있도록 public.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	JdbcConnectionDetails jdbcConnectionDetails() {
		return SharedMySqlContainer.createDatabase();
	}

}
