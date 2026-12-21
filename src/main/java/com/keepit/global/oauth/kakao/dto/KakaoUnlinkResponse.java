package com.keepit.global.oauth.kakao.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.databind.JsonNode;

/** 문자열이나 소수를 정수로 자동 변환하지 않도록 JSON의 숫자 타입을 유지한다. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KakaoUnlinkResponse(JsonNode id, JsonNode code) {

	// 범위를 벗어난 회원번호가 잘려서 요청한 번호와 일치하는 일을 막는다.
	public boolean matchesId(long kakaoId) {
		return id != null && id.isIntegralNumber() && id.canConvertToLong() && id.asLong() == kakaoId;
	}

	// 오류 메시지 문구와 관계없이 정수 코드 -101만 이미 해제된 연결로 처리한다.
	public boolean isAlreadyUnlinked() {
		return code != null && code.isIntegralNumber() && code.canConvertToLong() && code.asLong() == -101;
	}
}
