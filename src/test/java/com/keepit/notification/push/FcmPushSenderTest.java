package com.keepit.notification.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.client.json.gson.GsonFactory;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.firebase.FirebaseInitializer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

@ResourceLock("firebase-apps")
class FcmPushSenderTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(FirebaseInitializer.class, FcmPushSender.class, ClockConfig.class)
			.withPropertyValues("firebase.service-account-file=");

	@Test
	@DisplayName("키 없이 기동한 컨텍스트의 FCM 발송기는 비활성화 상태다")
	void disablesSenderWhenNoFirebaseAppExists() {
		// 키를 비워 실제 초기화 설정과 발송기 빈을 함께 확인한다.
		assertThat(FirebaseApp.getApps()).isEmpty();
		runner.run(context -> {
			assertThat(context).hasNotFailed().hasSingleBean(FcmPushSender.class);
			assertThat(context.getBean(PushSender.class).isEnabled()).isFalse();
			assertThat(FirebaseApp.getApps()).isEmpty();
		});
	}

	@Test
	@DisplayName("발송 시 SDK 메시지에 토큰·문구·문자열 데이터와 Android HIGH·rental 채널을 담는다")
	void sendsMappedAndroidMessageToSdk() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			PushSender sender = context.getBean(PushSender.class);
			assertThat(sender.isEnabled()).isFalse();

			// 빈 생성 뒤 SDK 앱이 생긴 상황을 만들고 네트워크 발송 경계만 모의 처리한다.
			String token = "synthetic-fcm-token";
			var pushMessage = new PushMessage("대여 신청이 수락됐어요", "거래 상세에서 일정과 거래 방법을 확인해 주세요.",
					Map.of("notificationId", "42", "type", "ACCEPTED", "rentalId", "101"));
			FirebaseApp sdkApp = mock(FirebaseApp.class);
			FirebaseMessaging messaging = mock(FirebaseMessaging.class);
			when(messaging.send(any(Message.class))).thenReturn("projects/keepit-test/messages/42");
			try (var apps = mockStatic(FirebaseApp.class); var sdk = mockStatic(FirebaseMessaging.class)) {
				apps.when(FirebaseApp::getApps).thenReturn(List.of(sdkApp));
				sdk.when(FirebaseMessaging::getInstance).thenReturn(messaging);
				assertThat(sender.isEnabled()).isTrue();
				assertThat(sender.send(token, pushMessage)).isEqualTo(new PushSendResult.Sent());
			}

			// SDK에 전달된 메시지를 실제 SDK 직렬화기로 읽어 발송 본문의 필드와 값 타입을 확인한다.
			ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
			verify(messaging).send(captor.capture());
			var json = JsonMapper.builder().build();
			var payload = json.readTree(GsonFactory.getDefaultInstance().toString(captor.getValue()));
			assertThat(payload.path("token").asString()).isEqualTo(token);
			assertThat(payload.at("/notification/title").asString()).isEqualTo("대여 신청이 수락됐어요");
			assertThat(payload.at("/notification/body").asString()).isEqualTo("거래 상세에서 일정과 거래 방법을 확인해 주세요.");
			assertThat(payload.path("data")).isEqualTo(json.readTree("""
					{"notificationId":"42","type":"ACCEPTED","rentalId":"101"}
					"""));
			assertThat(payload.at("/android/priority").asString()).isEqualTo("high");
			assertThat(payload.at("/android/notification/channel_id").asString()).isEqualTo("rental");
		});
	}
}
