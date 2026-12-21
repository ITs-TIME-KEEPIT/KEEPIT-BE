package com.keepit.global.oauth.kakao;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class KakaoPropertiesTest {

	@Test
	@DisplayName("카카오 설정을 문자열로 출력해도 어드민 키가 노출되지 않는다")
	void hidesAdminKeyInToString() {
		// 실제 키 대신 식별 가능한 테스트 값을 넣어 record의 기본 출력에 섞이는지 확인한다.
		String key = "test-only-private-admin-key";
		var properties = new KakaoProperties(1659627L, key);

		assertThat(properties.toString()).doesNotContain(key);
	}
}
