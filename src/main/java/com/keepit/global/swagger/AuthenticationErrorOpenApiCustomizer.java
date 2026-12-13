package com.keepit.global.swagger;

import static com.keepit.auth.exception.AuthErrorCode.PROFILE_REQUIRED;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.UNAUTHORIZED_REQUEST;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.code.BaseResponseCode;
import com.keepit.global.security.PublicEndpoints;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;

public class AuthenticationErrorOpenApiCustomizer implements GlobalOpenApiCustomizer {

	@Override
	public void customise(OpenAPI openApi) {
		if (openApi.getPaths() == null) {
			return;
		}

		// API별 응답이 모인 뒤 일반 JWT 검사 대상에 공통 인증 오류를 추가한다.
		openApi.getPaths().forEach((path, pathItem) -> pathItem.readOperationsMap().forEach((method, operation) -> {
			if (PublicEndpoints.matches(HttpMethod.valueOf(method.name()), path)) {
				return;
			}
			if (operation.getResponses() == null) {
				operation.setResponses(new ApiResponses());
			}
			addMissingExamples(operation.getResponses(), UNAUTHORIZED_REQUEST);
			addMissingExamples(operation.getResponses(), SUSPENDED, PROFILE_REQUIRED);
		}));
	}

	private static void addMissingExamples(ApiResponses responses, BaseResponseCode first, BaseResponseCode... others) {
		// 기존 응답과 JSON 예시를 유지하면서 빠진 코드만 공통 형식으로 추가한다.
		String status = Integer.toString(first.getHttpStatus().value());
		ApiResponse response = responses.computeIfAbsent(status, key -> new ApiResponse());
		if (response.getContent() == null) {
			response.setContent(new Content());
		}
		MediaType mediaType = response.getContent().computeIfAbsent(APPLICATION_JSON_VALUE, key -> new MediaType());
		mediaType.setSchema(ApiErrorExamples.schema());
		addExample(mediaType, first);
		for (BaseResponseCode code : others) {
			addExample(mediaType, code);
		}

		// API별 설명이 있으면 그대로 사용하고, 새 응답에는 예시 코드 목록을 표시한다.
		if (!StringUtils.hasText(response.getDescription())) {
			response.description(String.join(", ", mediaType.getExamples().keySet()));
		}
	}

	private static void addExample(MediaType mediaType, BaseResponseCode code) {
		if (mediaType.getExamples() == null || !mediaType.getExamples().containsKey(code.getCode())) {
			mediaType.addExamples(code.getCode(), ApiErrorExamples.example(code, null));
		}
	}
}
