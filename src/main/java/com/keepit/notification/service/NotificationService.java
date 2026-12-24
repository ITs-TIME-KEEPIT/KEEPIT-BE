package com.keepit.notification.service;

import com.keepit.notification.entity.Notification;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.repository.NotificationRepository;
import com.keepit.rental.entity.Rental;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationService {

	private final NotificationRepository notificationRepository;
	private final PushDeliveryService pushDeliveryService;

	@Transactional(propagation = Propagation.MANDATORY)
	public void notifyRental(User recipient, Rental rental, NotificationType type) {
		// 탈퇴 뒤 거래가 종료돼도 이미 지운 알림함을 채우지 않는다.
		if (recipient.getStatus() == UserStatus.DELETED) {
			return;
		}

		// 알림과 기기별 작업을 대여 상태 변경과 같은 트랜잭션에 저장한다.
		Notification notification = notificationRepository.save(
				Notification.builder().user(recipient).rental(rental).type(type).build());
		pushDeliveryService.register(notification);
	}
}
