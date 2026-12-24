package com.keepit.notification.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.firebase.ErrorCode;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class FcmErrorClassifierTest {

	private static final Instant NOW = Instant.parse("2026-12-23T14:30:00Z");

	@Test
	@DisplayName("UNREGISTERED는 해당 기기 삭제를 알리는 결과로 분류한다")
	void classifiesUnregistered() {
		// 등록 해제만 전용 결과를 반환해 다른 영구 실패와 구분한다.
		assertThat(FcmErrorClassifier.classify(MessagingErrorCode.UNREGISTERED, Map.of(), NOW))
				.isEqualTo(new PushSendResult.Unregistered());
	}

	@ParameterizedTest
	@EnumSource(value = MessagingErrorCode.class, names = {"THIRD_PARTY_AUTH_ERROR"})
	@DisplayName("APNs 인증 오류는 기기를 보존하는 영구 실패로 분류한다")
	void classifiesPermanentMessagingErrors(MessagingErrorCode code) {
		// 재시도 헤더가 있어도 영구 오류는 중단 결과로 유지한다.
		assertThat(FcmErrorClassifier.classify(code, Map.of("Retry-After", "120"), NOW))
				.isEqualTo(new PushSendResult.PermanentFailure(code.name()));
	}

	@ParameterizedTest
	@EnumSource(value = MessagingErrorCode.class, names = {"SENDER_ID_MISMATCH", "INVALID_ARGUMENT"})
	@DisplayName("토큰 문제일 수 있는 거절은 서비스가 정리 여부를 판단하도록 토큰 거절로 분류한다")
	void classifiesTokenRejections(MessagingErrorCode code) {
		// 재시도 헤더가 있어도 재시도하지 않는 토큰 거절로 분류한다.
		assertThat(FcmErrorClassifier.classify(code, Map.of("Retry-After", "120"), NOW))
				.isEqualTo(new PushSendResult.TokenRejected(code.name()));
	}

	@ParameterizedTest
	@EnumSource(value = ErrorCode.class, names = {"UNAUTHENTICATED", "PERMISSION_DENIED", "FAILED_PRECONDITION"})
	@DisplayName("메시징 상세 코드 없는 인증·권한·설정 오류도 영구 실패로 분류한다")
	void classifiesPermanentSdkErrors(ErrorCode code) {
		// SDK 공통 오류 코드는 MessagingErrorCode와 별도 필드에서 전달된다.
		FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
		when(failure.getErrorCode()).thenReturn(code);
		assertThat(FcmErrorClassifier.classify(failure, NOW))
				.isEqualTo(new PushSendResult.PermanentFailure(code.name()));
	}

	@ParameterizedTest
	@EnumSource(value = MessagingErrorCode.class, names = {"QUOTA_EXCEEDED", "UNAVAILABLE", "INTERNAL"})
	@DisplayName("할당량·일시 불가·내부 오류는 재시도 가능한 실패로 분류한다")
	void classifiesRetryableMessagingErrors(MessagingErrorCode code) {
		// 재시도 헤더가 없으면 스케줄러가 기본 간격을 적용할 수 있도록 null을 둔다.
		assertThat(FcmErrorClassifier.classify(code, Map.of(), NOW))
				.isEqualTo(new PushSendResult.RetryableFailure(code.name(), null));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("networkFailures")
	@DisplayName("SDK 예외에 연결 오류나 타임아웃 원인이 있으면 IO_ERROR로 재시도한다")
	void classifiesNetworkFailures(String label, IOException cause) {
		// 메시징 전용 코드가 없는 SDK 예외에서 IO 원인을 읽고 원문 대신 고정 코드만 반환한다.
		FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
		when(failure.getErrorCode()).thenReturn(ErrorCode.UNKNOWN);
		when(failure.getCause()).thenReturn(cause);
		assertThat(FcmErrorClassifier.classify(failure, NOW))
				.isEqualTo(new PushSendResult.RetryableFailure("IO_ERROR", null));
	}

	@Test
	@DisplayName("분류할 수 없는 오류에는 UNKNOWN 코드로 재시도를 예약한다")
	void classifiesUnknownFailureWithoutReturningRawError() {
		// 알려진 코드와 IO 원인이 없으면 비공개 메시지를 결과에 담지 않는다.
		FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
		when(failure.getErrorCode()).thenReturn(ErrorCode.UNKNOWN);
		when(failure.getMessage()).thenReturn("private SDK error text");
		assertThat(FcmErrorClassifier.classify(failure, NOW))
				.isEqualTo(new PushSendResult.RetryableFailure("UNKNOWN", null));
		assertThat(FcmErrorClassifier.classify(null, Map.of(), NOW))
				.isEqualTo(new PushSendResult.RetryableFailure("UNKNOWN", null));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("retryAfterHeaders")
	@DisplayName("Retry-After의 초와 HTTP 날짜를 읽고 유효하지 않으면 기본 간격을 사용한다")
	void parsesRetryAfter(String label, Map<String, Object> headers, Instant expected) {
		// 고정된 실패 시각으로 헤더를 해석해 시간이 지나도 같은 결과가 나오는지 확인한다.
		assertThat(FcmErrorClassifier.classify(MessagingErrorCode.UNAVAILABLE, headers, NOW))
				.isEqualTo(new PushSendResult.RetryableFailure("UNAVAILABLE", expected));
	}

	private static Stream<Arguments> networkFailures() {
		return Stream.of(
				arguments("연결 실패", new IOException("private connection error")),
				arguments("응답 시간 초과", new SocketTimeoutException("private timeout error")));
	}

	private static Stream<Arguments> retryAfterHeaders() {
		// SDK 헤더는 단일 문자열 또는 헤더 값 목록으로 전달될 수 있다.
		Instant twoMinutesLater = Instant.parse("2026-12-23T14:32:00Z");
		return Stream.of(
				arguments("초", Map.of("Retry-After", "120"), twoMinutesLater),
				arguments("소문자 헤더 키와 값 목록", Map.of("retry-after", List.of("120")), twoMinutesLater),
				arguments("혼합 대소문자와 HTTP 날짜",
						Map.of("rEtRy-AfTeR", "Wed, 23 Dec 2026 14:32:00 GMT"), twoMinutesLater),
				arguments("헤더 없음", Map.of(), null),
				arguments("이미 지난 날짜", Map.of("Retry-After", "Wed, 23 Dec 2026 14:29:59 GMT"), null),
				arguments("음수", Map.of("Retry-After", "-1"), null),
				arguments("파싱할 수 없는 값", Map.of("Retry-After", "broken-value"), null));
	}
}
