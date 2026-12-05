package com.keepit.global.security;

import java.util.regex.Pattern;

/**
 * Authorization 헤더에서 토큰 값을 꺼내는 공통 규칙.
 * {@code Bearer <token>}과 {@code <token>}을 모두 받고, 스킴 이름(Bearer)은 대소문자를 구분하지 않는다.
 */
public final class AuthorizationHeaders {

	// RFC 9110 token68 형식의 토큰 값만 허용하고, 앞의 Bearer 스킴과 공백은 선택이다.
	private static final Pattern TOKEN_HEADER =
			Pattern.compile("(?:(?i:Bearer) +)?([A-Za-z0-9._~+/-]+=*)");

	private AuthorizationHeaders() {
	}

	/** 형식에 맞는 토큰 값을 돌려주고, 누락·형식 오류이면 {@code null}을 돌려준다. */
	public static String extractToken(String authorization) {
		// 헤더가 없거나 스킴 이름만 있으면 토큰이 없는 것으로 본다.
		if (authorization == null || "Bearer".equalsIgnoreCase(authorization)) {
			return null;
		}
		// 접두사 유무와 관계없이 토큰 값만 꺼내고, 공백·쉼표가 섞인 값이나 다른 스킴은 거부한다.
		var match = TOKEN_HEADER.matcher(authorization);
		return match.matches() ? match.group(1) : null;
	}

}
