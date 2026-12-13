package com.keepit.global.swagger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;

class AuthenticationErrorOpenApiCustomizerTest {

	@Test
	void addsMissingAuthenticationExamplesAndKeepsOperationSpecificDocumentation() {
		// 기존 401·403 설명과 API가 따로 정의한 403 예시를 준비한다.
		Example suspended = new Example().summary("요청자가 일시 정지됨");
		Example denied = new Example().summary("이 거래에 접근할 수 없음");
		var forbiddenJson = new MediaType().addExamples("AUTH_403_1", suspended).addExamples("GLOBAL_403", denied);
		var unauthorized = new ApiResponse().description("로그인 확인 필요");
		var forbidden = new ApiResponse().description("거래 접근 조건 불충족")
				.content(new Content().addMediaType(APPLICATION_JSON_VALUE, forbiddenJson));
		var notFound = new ApiResponse().description("거래 없음");
		var operation = new Operation().responses(new ApiResponses()
				.addApiResponse("401", unauthorized).addApiResponse("403", forbidden).addApiResponse("404", notFound));
		var document = new OpenAPI().path("/api/v1/rentals/{rentalId}", new PathItem().get(operation));

		// 여러 번 적용해도 기존 문서는 유지하고 빠진 공통 예시만 한 번 추가한다.
		var customizer = new AuthenticationErrorOpenApiCustomizer();
		customizer.customise(document);
		customizer.customise(document);
		assertThat(operation.getResponses().get("404")).isSameAs(notFound);
		assertThat(unauthorized.getDescription()).isEqualTo("로그인 확인 필요");
		assertThat(forbidden.getDescription()).isEqualTo("거래 접근 조건 불충족");
		assertThat(forbiddenJson.getExamples()).containsOnlyKeys("AUTH_403_1", "GLOBAL_403", "AUTH_403_2");
		assertThat(forbiddenJson.getExamples().get("AUTH_403_1")).isSameAs(suspended);
		assertThat(forbiddenJson.getExamples().get("GLOBAL_403")).isSameAs(denied);

		// 공통 예시는 기존 오류 응답과 동일한 스키마·요약·본문 형식을 사용한다.
		var unauthorizedJson = unauthorized.getContent().get(APPLICATION_JSON_VALUE);
		assertThat(unauthorizedJson.getSchema().get$ref()).isEqualTo("#/components/schemas/ErrorResponse");
		assertThat(unauthorizedJson.getExamples()).containsOnlyKeys("GLOBAL_401");
		var example = unauthorizedJson.getExamples().get("GLOBAL_401");
		assertThat(example.getSummary()).isEqualTo("GLOBAL_401 · 인증이 필요합니다.");
		var value = Json.mapper().valueToTree(example.getValue());
		assertThat(value.path("success").asBoolean()).isFalse();
		assertThat(value.path("timestamp").asText()).isEqualTo("2026-12-10 14:30:00");
		assertThat(value.path("data").isNull()).isTrue();
	}
}
