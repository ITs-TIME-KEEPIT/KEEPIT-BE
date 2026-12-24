package com.keepit.notification.push;

import com.google.firebase.ErrorCode;
import com.google.firebase.IncomingHttpResponse;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** SDK 오류를 원문이나 기기 정보 없이 발송 결과로 변환한다. */
public final class FcmErrorClassifier {

	private FcmErrorClassifier() {
	}

	public static PushSendResult classify(MessagingErrorCode code, Map<String, Object> headers, Instant now) {
		// 상세 코드가 없으면 기본 재시도 정책을 적용할 수 있도록 고정 코드를 반환한다.
		if (code == null) {
			return retryable("UNKNOWN", headers, now);
		}

		// 등록 해제는 바로 정리하고, 토큰 거절은 서비스가 서버 설정 정상 여부를 확인한 뒤 정리한다.
		return switch (code) {
			case UNREGISTERED -> new PushSendResult.Unregistered();
			case SENDER_ID_MISMATCH, INVALID_ARGUMENT -> new PushSendResult.TokenRejected(code.name());
			case THIRD_PARTY_AUTH_ERROR -> new PushSendResult.PermanentFailure(code.name());
			case QUOTA_EXCEEDED, UNAVAILABLE, INTERNAL -> retryable(code.name(), headers, now);
		};
	}

	public static PushSendResult classify(FirebaseMessagingException exception, Instant now) {
		// 메시징 상세 코드가 있으면 우선 사용하고 HTTP 응답이 있을 때만 헤더를 꺼낸다.
		IncomingHttpResponse response = exception.getHttpResponse();
		Map<String, Object> headers = response == null ? Map.of() : response.getHeaders();
		MessagingErrorCode messagingCode = exception.getMessagingErrorCode();
		if (messagingCode != null) {
			return classify(messagingCode, headers, now);
		}

		// 상세 코드가 없어도 인증·권한·프로젝트 설정 오류는 기기를 보존한 채 중단한다.
		ErrorCode code = exception.getErrorCode();
		if (code == ErrorCode.UNAUTHENTICATED || code == ErrorCode.PERMISSION_DENIED
				|| code == ErrorCode.FAILED_PRECONDITION || code == ErrorCode.NOT_FOUND
				|| code == ErrorCode.INVALID_ARGUMENT) {
			return new PushSendResult.PermanentFailure(code.name());
		}

		// 응답 없이 실패한 IO와 타임아웃은 원인 메시지가 없는 고정 코드로 재시도한다.
		if ((response == null && exception.getCause() instanceof IOException) || code == ErrorCode.DEADLINE_EXCEEDED) {
			return retryable("IO_ERROR", headers, now);
		}

		// SDK 공통 일시 오류에도 재시도 헤더를 적용하고 나머지는 미분류 오류로 처리한다.
		if (code == ErrorCode.RESOURCE_EXHAUSTED || code == ErrorCode.UNAVAILABLE || code == ErrorCode.INTERNAL) {
			return retryable(code.name(), headers, now);
		}
		return classify(null, headers, now);
	}

	private static PushSendResult.RetryableFailure retryable(String code, Map<String, Object> headers, Instant now) {
		return new PushSendResult.RetryableFailure(code, parseRetryAfter(headers, now));
	}

	private static Instant parseRetryAfter(Map<String, Object> headers, Instant now) {
		// SDK가 준 헤더에서 대소문자를 구분하지 않고 Retry-After 값을 찾는다.
		if (headers == null) {
			return null;
		}
		for (Map.Entry<String, Object> header : headers.entrySet()) {
			if ("Retry-After".equalsIgnoreCase(header.getKey())) {
				return parseRetryAfterValue(header.getValue(), now);
			}
		}
		return null;
	}

	private static Instant parseRetryAfterValue(Object value, Instant now) {
		// SDK가 헤더를 목록으로 전달하면 첫 값을 사용한다.
		Object first = value instanceof List<?> values ? (values.isEmpty() ? null : values.get(0)) : value;
		if (!(first instanceof String) && !(first instanceof Number)) {
			return null;
		}

		// 숫자는 실패 시각에 더할 초로 해석하고, HTTP 날짜는 과거가 아닌 경우에만 사용한다.
		String text = first.toString().strip();
		try {
			Instant retryAfter = text.chars().allMatch(character -> character >= '0' && character <= '9')
					? now.plusSeconds(Long.parseLong(text))
					: ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
			return retryAfter.isBefore(now) ? null : retryAfter;
		} catch (DateTimeException | ArithmeticException | NumberFormatException exception) {
			// 잘못된 헤더나 범위를 벗어난 값은 남기지 않고 기본 재시도 간격에 맡긴다.
			return null;
		}
	}
}
