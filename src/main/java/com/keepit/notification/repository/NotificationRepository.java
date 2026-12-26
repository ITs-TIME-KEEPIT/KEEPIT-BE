package com.keepit.notification.repository;

import com.keepit.notification.entity.Notification;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

	// 기존 읽음 상태 인덱스와 filesort를 피하고 회원별 알림 ID 인덱스를 역순으로 읽도록 힌트를 준다.
	String FIRST_PAGE_SQL = """
			SELECT /*+ INDEX(n idx_notifications_user_id_id) */
			    n.id AS notificationId, n.type, n.rental_id AS rentalId,
			    CAST(n.is_read AS SIGNED) AS readFlag, n.created_at AS createdAt
			FROM notifications n
			WHERE n.user_id = :userId
			ORDER BY n.id DESC
			""";

	// 다음 페이지도 같은 인덱스를 쓰되 직전 페이지의 마지막 ID 미만으로 범위를 제한한다.
	String CURSOR_PAGE_SQL = """
			SELECT /*+ INDEX(n idx_notifications_user_id_id) */
			    n.id AS notificationId, n.type, n.rental_id AS rentalId,
			    CAST(n.is_read AS SIGNED) AS readFlag, n.created_at AS createdAt
			FROM notifications n
			WHERE n.user_id = :userId AND n.id < :cursor
			ORDER BY n.id DESC
			""";

	// Slice가 Pageable의 크기보다 한 건 더 읽어 다음 페이지가 있는지 판단한다.
	@Query(value = FIRST_PAGE_SQL, nativeQuery = true)
	Slice<NotificationRow> findFirstPage(@Param("userId") Long userId, Pageable pageable);

	@Query(value = CURSOR_PAGE_SQL, nativeQuery = true)
	Slice<NotificationRow> findPageAfterCursor(@Param("userId") Long userId, @Param("cursor") Long cursor,
			Pageable pageable);

	// 대여를 조인하지 않고 목록에 필요한 컬럼만 읽는다. 읽음 상태는 JDBC에서 숫자로 받는다.
	interface NotificationRow {

		Long getNotificationId();

		String getType();

		Long getRentalId();

		Long getReadFlag();

		LocalDateTime getCreatedAt();
	}

	// 회원별 읽음 상태 인덱스로 읽지 않은 알림만 센다.
	long countByUserIdAndReadFalse(Long userId);

	// 읽음 처리 권한을 알림 조회와 함께 검사해 다른 회원의 알림을 읽지 않는다.
	Optional<Notification> findByIdAndUserId(Long notificationId, Long userId);
}
