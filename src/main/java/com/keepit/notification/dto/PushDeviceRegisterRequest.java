package com.keepit.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public record PushDeviceRegisterRequest(
		@Schema(type = "string", minLength = 1, maxLength = 2048, pattern = "^[!-~]+$",
				requiredMode = Schema.RequiredMode.REQUIRED,
				description = "FCM SDK에서 받은 등록 토큰. 공백과 제어 문자를 제외한 ASCII 1~2048자를 대소문자 그대로 보낸다.",
				example = "example-fcm-token")
		@JsonDeserialize(using = PushDeviceRegisterRequest.TokenDeserializer.class)
		String token) {

	// 요청 객체를 로그에 출력해도 토큰 원문은 가린다.
	@Override
	public String toString() {
		return "PushDeviceRegisterRequest[token=***]";
	}

	static final class TokenDeserializer extends ValueDeserializer<String> {

		@Override
		public String deserialize(JsonParser parser, DeserializationContext context) {
			// 숫자 같은 JSON 값의 문자열 변환을 막고 길이와 문자는 서비스에서 검증한다.
			if (parser.currentToken() != JsonToken.VALUE_STRING) {
				return context.reportInputMismatch(String.class, "FCM 등록 토큰은 JSON 문자열이어야 합니다.");
			}
			return parser.getString();
		}
	}
}
