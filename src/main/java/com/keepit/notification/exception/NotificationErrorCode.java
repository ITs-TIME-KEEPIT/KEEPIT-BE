package com.keepit.notification.exception;

import com.keepit.global.response.code.BaseResponseCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum NotificationErrorCode implements BaseResponseCode {

	// 거절된 토큰 원문이 응답이나 로그에 포함되지 않도록 고정 메시지를 사용한다.
	INVALID_PUSH_TOKEN("NOTIFICATION_400_1", HttpStatus.BAD_REQUEST, "FCM 등록 토큰을 확인해 주세요."),
	// 알림이 없거나 다른 회원의 알림이면 동일한 오류를 반환한다.
	NOTIFICATION_NOT_FOUND("NOTIFICATION_404_1", HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다.");

	private final String code;
	private final HttpStatus httpStatus;
	private final String message;
}
