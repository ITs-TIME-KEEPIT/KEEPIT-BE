package com.keepit.global.oauth.kakao;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "kakao")
public record KakaoProperties(@Positive long appId, String adminKey) {

	// 환경변수가 치환되지 않은 문자열도 실제 키로 전송하지 않는다.
	boolean hasAdminKey() {
		return adminKey != null && !adminKey.isBlank() && !"${KAKAO_ADMIN_KEY}".equals(adminKey);
	}

	// 설정 객체를 출력해도 어드민 키가 로그에 노출되지 않도록 가린다.
	@Override
	public String toString() {
		return "KakaoProperties[appId=" + appId + ", adminKey=***]";
	}
}
