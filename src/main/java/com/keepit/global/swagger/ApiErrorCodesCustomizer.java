package com.keepit.global.swagger;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.code.BaseResponseCode;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;

public class ApiErrorCodesCustomizer implements OperationCustomizer {

	@Override
	public Operation customize(Operation operation, HandlerMethod handlerMethod) {
		// 구현 메서드와 문서 인터페이스에서 선언을 찾고, 적용하지 않은 API 응답은 그대로 둔다.
		ApiErrorCodes annotation = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), ApiErrorCodes.class);
		if (annotation == null) {
			return operation;
		}

		// 같은 HTTP 상태 안에서 도메인별 코드 선언 순서를 보존한다.
		List<BaseResponseCode> codes = new ArrayList<>();
		Collections.addAll(codes, annotation.auth());
		Collections.addAll(codes, annotation.image());
		Collections.addAll(codes, annotation.global());
		Collections.addAll(codes, annotation.user());
		Collections.addAll(codes, annotation.rental());
		Collections.addAll(codes, annotation.notification());

		// 코드 문자열 오타나 선언 누락이 있으면 응답을 만들기 전에 문서 생성을 중단한다.
		Map<String, ApiErrorCodes.Detail> detailsByCode = new HashMap<>();
		for (ApiErrorCodes.Detail detail : annotation.details()) {
			if (codes.stream().noneMatch(code -> code.getCode().equals(detail.code()))) {
				throw new IllegalStateException("Undeclared @ApiErrorCodes detail code " + detail.code()
						+ " on " + handlerMethod.getMethod());
			}
			detailsByCode.put(detail.code(), detail);
		}

		// HTTP 상태 오름차순으로 응답을 생성한다.
		Map<Integer, List<BaseResponseCode>> codesByStatus = codes.stream()
				.collect(Collectors.groupingBy(code -> code.getHttpStatus().value(), TreeMap::new, Collectors.toList()));
		if (codesByStatus.isEmpty()) {
			return operation;
		}

		// 선언된 상태의 응답을 순서대로 다시 넣고, 기존 설명과 다른 상태의 응답은 유지한다.
		if (operation.getResponses() == null) {
			operation.setResponses(new ApiResponses());
		}
		ApiResponses responses = operation.getResponses();
		codesByStatus.forEach((status, statusCodes) -> {
			String statusKey = status.toString();
			ApiResponse existing = responses.remove(statusKey);
			responses.addApiResponse(statusKey, withErrorExamples(existing, statusCodes, detailsByCode));
		});
		return operation;
	}

	private ApiResponse withErrorExamples(ApiResponse existing, List<BaseResponseCode> codes,
			Map<String, ApiErrorCodes.Detail> detailsByCode) {
		// 공통 스키마와 코드별 예시로 콘텐츠를 교체하고 설명이 비었으면 코드 목록을 표시한다.
		MediaType mediaType = new MediaType().schema(ApiErrorExamples.schema());
		for (BaseResponseCode code : codes) {
			mediaType.addExamples(code.getCode(), ApiErrorExamples.example(code, detailsByCode.get(code.getCode())));
		}
		ApiResponse response = existing == null ? new ApiResponse() : existing;
		if (!StringUtils.hasText(response.getDescription())) {
			response.description(String.join(", ", mediaType.getExamples().keySet()));
		}
		return response.content(new Content().addMediaType(APPLICATION_JSON_VALUE, mediaType));
	}

}
