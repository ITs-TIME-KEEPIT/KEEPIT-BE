package com.keepit.notification.push;

import java.util.Map;

/** 기기 토큰과 SDK 설정을 제외한 푸시 문구와 문자열 데이터다. */
public record PushMessage(String title, String body, Map<String, String> data) {
}
