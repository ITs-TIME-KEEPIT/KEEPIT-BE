package com.keepit.notification.service;

import com.keepit.global.exception.BaseException;
import com.keepit.notification.dto.NotificationItemResponse;
import com.keepit.notification.dto.NotificationListResponse;
import com.keepit.notification.dto.UnreadNotificationCountResponse;
import com.keepit.notification.entity.Notification;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.exception.NotificationErrorCode;
import com.keepit.notification.repository.NotificationRepository;
import com.keepit.notification.repository.NotificationRepository.NotificationRow;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationQueryService {

	private final NotificationRepository notificationRepository;

	public NotificationListResponse getMyNotifications(Long userId, Long cursor, int size) {
		// 커서 유무에 따라 쿼리를 나누고 Slice로 전체 개수 조회를 생략한다.
		PageRequest pageRequest = PageRequest.ofSize(size);
		Slice<NotificationRow> slice = cursor == null
				? notificationRepository.findFirstPage(userId, pageRequest)
				: notificationRepository.findPageAfterCursor(userId, cursor, pageRequest);

		// 네이티브 조회의 문자열 타입과 숫자 읽음 값을 기존 응답의 enum과 boolean으로 변환한다.
		List<NotificationItemResponse> content = slice.getContent().stream()
				.map(row -> new NotificationItemResponse(row.getNotificationId(), NotificationType.valueOf(row.getType()),
						row.getRentalId(), row.getReadFlag() != 0, row.getCreatedAt()))
				.toList();

		// 다음 페이지가 있을 때만 현재 페이지의 마지막 알림 ID를 전달한다.
		Long nextCursor = slice.hasNext() ? content.get(content.size() - 1).notificationId() : null;
		return new NotificationListResponse(content, nextCursor, slice.hasNext());
	}

	public UnreadNotificationCountResponse getUnreadCount(Long userId) {
		// 전체 읽음 상태를 조회하지 않고 본인이 아직 읽지 않은 알림 수만 센다.
		return new UnreadNotificationCountResponse(notificationRepository.countByUserIdAndReadFalse(userId));
	}

	@Transactional
	public void markAsRead(Long userId, Long notificationId) {
		// 알림이 없거나 다른 회원의 알림이면 같은 오류를 반환한다.
		Notification notification = notificationRepository.findByIdAndUserId(notificationId, userId)
				.orElseThrow(() -> new BaseException(NotificationErrorCode.NOTIFICATION_NOT_FOUND));

		// 읽음 상태를 true로 바꾸고 트랜잭션이 끝날 때 저장한다. 이미 읽었어도 성공한다.
		notification.markAsRead();
	}
}
