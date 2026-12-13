package com.keepit.global.config;

import com.keepit.global.response.ErrorResponse;
import com.keepit.global.swagger.ApiErrorCodesCustomizer;
import com.keepit.global.swagger.AuthenticationErrorOpenApiCustomizer;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfig {

	private static final String BEARER_AUTH = "bearerAuth";
	public static final String KAKAO_BEARER_AUTH = "kakaoBearerAuth";
	public static final String KEEPIT_REFRESH_BEARER_AUTH = "keepitRefreshBearerAuth";

	@Bean
	public ApiErrorCodesCustomizer apiErrorCodesCustomizer() {
		// 오류 코드를 선언한 API에 상태별 스키마와 예시를 적용한다.
		return new ApiErrorCodesCustomizer();
	}

	@Bean
	public AuthenticationErrorOpenApiCustomizer authenticationErrorOpenApiCustomizer() {
		// 일반 JWT 검사 대상 API에 공통 인증 오류를 문서화한다.
		return new AuthenticationErrorOpenApiCustomizer();
	}

	@Bean
	public OpenAPI openAPI() {
		// 수동 오류 문서가 없어도 자동 생성된 ErrorResponse 참조를 해석할 수 있게 한다.
		Components components = new Components();
		ModelConverters.getInstance().read(ErrorResponse.class).forEach(components::addSchemas);

		// 일반 API 인증을 기본으로 두고 로그인과 재발급에 각 토큰 입력을 제공한다.
		return new OpenAPI()
				.info(new Info()
						.title("KEEPIT API")
						.description("KEEPIT 백엔드 API 문서")
						.version("v1"))
				.addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
				.components(components
						// Authorize 창에서 토큰별 용도를 구분한다.
						.addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.bearerFormat("JWT")
								.description("백엔드가 발급한 KEEPIT JWT 토큰. 로그인 응답의 accessToken을 넣고, "
										+ "프로필 등록 전에는 signupToken을 넣는다. 일반 API와 프로필 등록에 사용한다. "
										+ "Bearer 접두사 없이 토큰 값만 입력한다."))
						.addSecuritySchemes(KAKAO_BEARER_AUTH, new SecurityScheme()
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.description("카카오가 발급한 accessToken(카카오 모바일 SDK 로그인 결과). "
										+ "POST /api/v1/auth/kakao/login 하나에만 사용한다. "
										+ "Bearer 접두사 없이 토큰 값만 입력한다."))
						.addSecuritySchemes(KEEPIT_REFRESH_BEARER_AUTH, new SecurityScheme()
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.bearerFormat("JWT")
								.description("KEEPIT 로그인 또는 프로필 등록 응답의 refreshToken. "
										+ "POST /api/v1/auth/kakao/refresh에서 사용한다. "
										+ "Bearer 접두사 없이 토큰 값만 입력한다.")));
	}

}
