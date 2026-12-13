package com.keepit.global.swagger;

import com.keepit.global.response.code.BaseResponseCode;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Schema;
import org.springframework.util.StringUtils;

/** 공통 인증 오류와 API별 오류 예시에 같은 응답 형식을 적용한다. */
final class ApiErrorExamples {

	private static final String ERROR_SCHEMA_REF = "#/components/schemas/ErrorResponse";
	private static final String EXAMPLE_TIMESTAMP = "2026-12-10 14:30:00";

	private ApiErrorExamples() {}

	static Schema<?> schema() {
		return new Schema<>().$ref(ERROR_SCHEMA_REF);
	}

	static Example example(BaseResponseCode code, ApiErrorCodes.Detail detail) {
		// ErrorResponse 직렬화 순서에 맞추고 data의 null을 JSON에 명시한다.
		var value = Json.mapper().createObjectNode()
				.put("success", false)
				.put("timestamp", EXAMPLE_TIMESTAMP)
				.put("code", code.getCode())
				.put("httpStatus", code.getHttpStatus().value())
				.put("message", code.getMessage())
				.putNull("data");

		// 드롭다운에서 코드로 찾을 수 있게 하고, API별 요약이 비어 있으면 enum 메시지를 표시한다.
		String summary = detail != null && StringUtils.hasText(detail.summary()) ? detail.summary() : code.getMessage();
		String description = detail != null && StringUtils.hasText(detail.description()) ? detail.description() : null;
		return new Example().summary(code.getCode() + " · " + summary).description(description).value(value);
	}
}
