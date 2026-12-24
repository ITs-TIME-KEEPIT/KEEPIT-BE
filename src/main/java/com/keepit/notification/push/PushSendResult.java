package com.keepit.notification.push;

import java.time.Instant;

/** 발송 호출의 결과를 처리 정책에 필요한 값으로 한정한다. */
public sealed interface PushSendResult {

	record Sent() implements PushSendResult {
	}

	// FCM에서 명시적으로 등록 해제된 기기만 식별한다.
	record Unregistered() implements PushSendResult {
	}

	// 토큰이 잘못됐거나 다른 Firebase 프로젝트의 토큰일 수 있는 거절. 서버 설정 오류와 구분되지 않아
	// 최근 발송 성공으로 서버 설정이 정상임이 확인될 때만 기기를 정리한다.
	record TokenRejected(String errorCode) implements PushSendResult {
	}

	record PermanentFailure(String errorCode) implements PushSendResult {
	}

	// Retry-After를 사용할 수 없으면 retryAfter는 null이다.
	record RetryableFailure(String errorCode, Instant retryAfter) implements PushSendResult {
	}
}
