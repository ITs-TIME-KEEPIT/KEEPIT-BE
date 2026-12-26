package com.keepit.notification.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.keepit.notification.entity.Notification;
import com.keepit.notification.entity.NotificationType;
import com.keepit.rental.entity.Rental;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.ReflectionTestUtils;

class PushMessageFactoryTest {

	@ParameterizedTest(name = "{0}")
	@MethodSource("rentalMessages")
	@DisplayName("대여 알림 타입에 해당하는 문구와 문자열 데이터 세 개를 만든다")
	void createsMessageForRentalNotification(NotificationType type, String title, String body) {
		// 저장된 대여·알림의 식별자를 DB 없이 재현한다.
		Rental rental = Rental.builder().build();
		ReflectionTestUtils.setField(rental, "id", 101L);
		Notification notification = notification(type, rental);

		// 실제 팩토리 결과의 문구와 데이터 전체를 비교한다.
		PushMessage message = PushMessageFactory.create(notification);
		assertThat(message.title()).isEqualTo(title);
		assertThat(message.body()).isEqualTo(body);
		assertThat(message.data()).containsExactlyInAnyOrderEntriesOf(Map.of(
				"notificationId", "42", "type", type.name(), "rentalId", "101"));
	}

	@Test
	@DisplayName("대여가 연결되지 않은 알림의 데이터에서는 rentalId를 생략한다")
	void omitsRentalIdForNotificationWithoutRental() {
		// 발송 대상 타입의 문구를 유지하면서 null FK는 메시지 데이터에 넣지 않는다.
		Notification notification = notification(NotificationType.ACCEPTED, null);
		PushMessage message = PushMessageFactory.create(notification);
		assertThat(message.title()).isEqualTo("대여 신청이 수락됐어요");
		assertThat(message.body()).isEqualTo("거래 상세에서 일정과 거래 방법을 확인해 주세요.");
		assertThat(message.data()).containsExactlyInAnyOrderEntriesOf(Map.of(
				"notificationId", "42", "type", "ACCEPTED"));
	}

	private static Stream<Arguments> rentalMessages() {
		// 발송 대상 일곱 타입의 잠금 화면 문구를 계획서대로 대조한다.
		return Stream.of(
				arguments(NotificationType.REQUEST_ARRIVED, "새로운 대여 신청이 도착했어요", "신청 내용을 확인하고 수락하거나 거절해 주세요."),
				arguments(NotificationType.ACCEPTED, "대여 신청이 수락됐어요", "거래 상세에서 일정과 거래 방법을 확인해 주세요."),
				arguments(NotificationType.REJECTED, "대여 신청이 거절됐어요", "거래 상세에서 거절 사유를 확인해 주세요."),
				arguments(NotificationType.CANCELED, "대여 거래가 취소됐어요", "거래 상세에서 취소된 내용을 확인해 주세요."),
				arguments(NotificationType.INVALIDATED, "대여 신청이 무효 처리됐어요", "이 신청으로는 거래를 진행할 수 없어요."),
				arguments(NotificationType.EXPIRED, "대여 신청이 만료됐어요", "응답 기한이 지나 신청이 자동으로 종료됐어요."),
				// 신고 결과는 거래에 딸려 오므로 rentalId도 함께 실린다. 처리 메모는 담지 않는다.
				arguments(NotificationType.ADMIN_STATUS_CHANGED, "신고 처리 결과가 나왔어요",
						"거래 상세에서 결과를 확인해 주세요."));
	}

	private static Notification notification(NotificationType type, Rental rental) {
		Notification notification = Notification.builder().type(type).rental(rental).build();
		ReflectionTestUtils.setField(notification, "id", 42L);
		return notification;
	}
}
