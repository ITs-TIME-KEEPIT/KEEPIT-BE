package com.keepit.global.security;

import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** 일반 액세스 토큰 검사에서 제외하는 경로를 보안 설정과 Swagger에서 공유한다. */
public final class PublicEndpoints {

	private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();

	// 로그인·재발급·프로필 등록의 토큰은 각 서비스에서 확인하고, 가입 전 닉네임 조회는 공개한다.
	private static final List<Endpoint> ENDPOINTS = List.of(
			new Endpoint(HttpMethod.POST, "/api/v1/auth/kakao/login"),
			new Endpoint(HttpMethod.POST, "/api/v1/auth/kakao/refresh"),
			new Endpoint(HttpMethod.POST, "/api/v1/users/profile"),
			new Endpoint(HttpMethod.GET, "/api/v1/users/nickname/availability"),
			new Endpoint(null, "/swagger-ui.html"), new Endpoint(null, "/swagger-ui/**"),
			new Endpoint(null, "/v3/api-docs/**"), new Endpoint(null, "/actuator/health"));

	private static final RequestMatcher REQUEST_MATCHER = new OrRequestMatcher(
			ENDPOINTS.stream().map(Endpoint::requestMatcher).toList());

	private PublicEndpoints() {}

	public static RequestMatcher requestMatcher() {
		return REQUEST_MATCHER;
	}

	public static boolean matches(HttpMethod method, String path) {
		// OpenAPI 경로에도 보안 설정과 같은 HTTP 메서드와 경로 패턴을 적용한다.
		PathContainer pathContainer = PathContainer.parsePath(path);
		return ENDPOINTS.stream().anyMatch(endpoint -> endpoint.matches(method, pathContainer));
	}

	private record Endpoint(HttpMethod method, PathPattern pattern) {

		private Endpoint(HttpMethod method, String path) {
			this(method, PathPatternParser.defaultInstance.parse(path));
		}

		private RequestMatcher requestMatcher() {
			String path = pattern.getPatternString();
			return method == null ? PATHS.matcher(path) : PATHS.matcher(method, path);
		}

		private boolean matches(HttpMethod requestMethod, PathContainer path) {
			return (method == null || method.equals(requestMethod)) && pattern.matches(path);
		}
	}
}
