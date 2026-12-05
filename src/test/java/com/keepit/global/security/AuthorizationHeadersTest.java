package com.keepit.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuthorizationHeadersTest {

	@ParameterizedTest
	@ValueSource(strings = {"Bearer abc.DEF-1_2", "bearer abc.DEF-1_2", "BEARER abc.DEF-1_2", "Bearer  abc.DEF-1_2",
			"abc.DEF-1_2"})
	void Bearer_접두사는_선택이고_대소문자를_구분하지_않는다(String header) {
		// 토큰 값 자체의 대소문자는 그대로 유지한다
		assertThat(AuthorizationHeaders.extractToken(header)).isEqualTo("abc.DEF-1_2");
	}

	@Test
	void token68_끝의_패딩도_토큰에_포함한다() {
		assertThat(AuthorizationHeaders.extractToken("Bearer YWJj+/==")).isEqualTo("YWJj+/==");
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "Bearer", "bearer", "Bearer ", " Bearer token", "Basic token", "Bearer a b", "a b",
			"Bearer a,b", "a,b"})
	void 토큰이_없거나_형식이_다르면_null이다(String header) {
		assertThat(AuthorizationHeaders.extractToken(header)).isNull();
	}

	@Test
	void 헤더가_없으면_null이다() {
		assertThat(AuthorizationHeaders.extractToken(null)).isNull();
	}

}
