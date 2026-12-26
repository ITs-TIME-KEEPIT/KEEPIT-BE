package com.keepit.notification.push;

import com.keepit.notification.entity.Notification;
import java.util.HashMap;
import java.util.Map;

/** 거래 알림의 타입과 식별자로 잠금 화면 메시지를 만든다. */
public final class PushMessageFactory {

	private PushMessageFactory() {
	}

	public static PushMessage create(Notification notification) {
		// 거래 화면을 열 때 필요한 식별자만 문자열로 전달하고 대여 ID가 없으면 생략한다.
		Map<String, String> data = new HashMap<>();
		data.put("notificationId", notification.getId().toString());
		data.put("type", notification.getType().name());
		if (notification.getRental() != null) {
			data.put("rentalId", notification.getRental().getId().toString());
		}
		Map<String, String> messageData = Map.copyOf(data);

		// 잠금 화면 문구는 타입으로만 정해 상대방의 개인정보와 구체적인 종료 사유를 가린다.
		return switch (notification.getType()) {
			case REQUEST_ARRIVED -> new PushMessage("새로운 대여 신청이 도착했어요",
					"신청 내용을 확인하고 수락하거나 거절해 주세요.", messageData);
			case ACCEPTED -> new PushMessage("대여 신청이 수락됐어요",
					"거래 상세에서 일정과 거래 방법을 확인해 주세요.", messageData);
			case REJECTED -> new PushMessage("대여 신청이 거절됐어요",
					"거래 상세에서 거절 사유를 확인해 주세요.", messageData);
			case CANCELED -> new PushMessage("대여 거래가 취소됐어요",
					"거래 상세에서 취소된 내용을 확인해 주세요.", messageData);
			case INVALIDATED -> new PushMessage("대여 신청이 무효 처리됐어요",
					"이 신청으로는 거래를 진행할 수 없어요.", messageData);
			case EXPIRED -> new PushMessage("대여 신청이 만료됐어요",
					"응답 기한이 지나 신청이 자동으로 종료됐어요.", messageData);
			case ADMIN_STATUS_CHANGED -> new PushMessage("신고 처리 결과가 나왔어요",
					"거래 상세에서 결과를 확인해 주세요.", messageData);
			default -> throw new IllegalArgumentException("푸시 발송을 지원하지 않는 알림 유형입니다.");
		};
	}
}
