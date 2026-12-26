package com.keepit.global.config;

import com.keepit.global.security.PublicEndpoints;
import com.keepit.global.security.jwt.JwtAccessDeniedHandler;
import com.keepit.global.security.jwt.JwtAuthenticationEntryPoint;
import com.keepit.global.security.jwt.JwtAuthenticationFilter;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.user.repository.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
public class SecurityConfig {

	// 접근 허용과 JWT 검사 제외에 Swagger와 같은 공개 경로 목록을 사용한다.
	private static final RequestMatcher PUBLIC_OR_REGISTRATION = PublicEndpoints.requestMatcher();

	private final JwtTokenProvider jwtTokenProvider;
	private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
	private final JwtAccessDeniedHandler jwtAccessDeniedHandler;

	public SecurityConfig(JwtTokenProvider jwtTokenProvider, JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint,
			JwtAccessDeniedHandler jwtAccessDeniedHandler) {
		this.jwtTokenProvider = jwtTokenProvider;
		this.jwtAuthenticationEntryPoint = jwtAuthenticationEntryPoint;
		this.jwtAccessDeniedHandler = jwtAccessDeniedHandler;
	}

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http, UserRepository users) throws Exception {
		return http
				.csrf(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				// 회원 세션을 삭제하는 KEEPIT 로그아웃 API만 사용한다.
				.logout(AbstractHttpConfigurer::disable)
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(PUBLIC_OR_REGISTRATION).permitAll()
						// 운영자 전용 API. 권한은 요청마다 DB의 회원 역할로 다시 판정한다(JwtAuthenticationFilter).
						.requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
						.anyRequest().authenticated())
				.exceptionHandling(e -> e
						.authenticationEntryPoint(jwtAuthenticationEntryPoint)
						.accessDeniedHandler(jwtAccessDeniedHandler))
				.addFilterBefore(new JwtAuthenticationFilter(jwtTokenProvider, users, jwtAccessDeniedHandler, PUBLIC_OR_REGISTRATION), UsernamePasswordAuthenticationFilter.class)
				.build();
	}

}
