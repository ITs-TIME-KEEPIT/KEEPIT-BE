package com.keepit.notification.push;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.AndroidNotification;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Fallback;
import org.springframework.stereotype.Component;

// 다른 발송기 빈을 등록한 테스트에서는 그 빈을 사용하고 평소에는 FCM으로 발송한다.
@Fallback
@Component
@RequiredArgsConstructor
public class FcmPushSender implements PushSender {

	private final Clock clock;

	@Override
	public boolean isEnabled() {
		// 빈 생성 순서와 관계없이 호출 시점에 앱 초기화 여부를 확인한다.
		return !FirebaseApp.getApps().isEmpty();
	}

	@Override
	public PushSendResult send(String token, PushMessage message) {
		// 발송할 때만 기본 앱의 SDK를 조회하고 성공한 경우에만 Sent를 반환한다.
		try {
			FirebaseMessaging.getInstance().send(toSdkMessage(token, message));
			return new PushSendResult.Sent();
		} catch (FirebaseMessagingException exception) {
			// 응답 원문과 토큰을 노출하지 않고 코드와 재시도 시각만 전달한다.
			return FcmErrorClassifier.classify(exception, clock.instant());
		} catch (RuntimeException exception) {
			// 메시지 변환이나 SDK 호출 중 예기치 못한 예외도 원문 없이 재시도 결과로 처리한다.
			return new PushSendResult.RetryableFailure("UNKNOWN", null);
		}
	}

	// FID 전환 전까지는 앱이 등록한 기존 FCM 토큰으로 대상 기기를 지정한다.
	@SuppressWarnings("deprecation")
	private Message toSdkMessage(String token, PushMessage message) {
		// Android 거래 알림은 높은 우선순위로 rental 채널에 표시한다.
		AndroidConfig androidConfig = AndroidConfig.builder()
				.setPriority(AndroidConfig.Priority.HIGH)
				.setNotification(AndroidNotification.builder().setChannelId("rental").build())
				.build();

		// SDK 메시지에는 팩토리가 만든 문구와 문자열 데이터를 그대로 전달한다.
		return Message.builder()
				.setToken(token)
				.setNotification(Notification.builder().setTitle(message.title()).setBody(message.body()).build())
				.putAllData(message.data())
				.setAndroidConfig(androidConfig)
				.build();
	}
}
