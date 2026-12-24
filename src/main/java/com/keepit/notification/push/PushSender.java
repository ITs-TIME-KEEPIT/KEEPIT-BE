package com.keepit.notification.push;

/** 알림 메시지 발송을 SDK 구현과 분리한다. */
public interface PushSender {

	// 호출 시점에 발송을 사용할 수 있는지 확인한다.
	boolean isEnabled();

	// 한 기기에 발송하고 결과는 토큰 원문을 포함하지 않는 값으로 돌려준다.
	PushSendResult send(String token, PushMessage message);
}
