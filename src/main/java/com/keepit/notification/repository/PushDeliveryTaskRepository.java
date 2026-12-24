package com.keepit.notification.repository;

import com.keepit.notification.entity.PushDeliveryTask;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 알림을 기기별로 발송할 작업을 저장한다. */
public interface PushDeliveryTaskRepository extends JpaRepository<PushDeliveryTask, Long> {

	// 주기 시작 시점에 처리할 수 있는 작업 ID를 최대 500개까지 조회한다.
	@Query(value = """
			SELECT id FROM push_delivery_tasks
			WHERE stopped_at IS NULL AND next_attempt_at <= :cutoff
			ORDER BY next_attempt_at, id
			LIMIT 500
			""", nativeQuery = true)
	List<Long> findDueIds(@Param("cutoff") LocalDateTime cutoff);

	// 기기부터 잠글 수 있도록 작업 행은 아직 잠그지 않고 기기 ID만 읽는다.
	@Query(value = "SELECT push_device_id FROM push_delivery_tasks WHERE id = :taskId", nativeQuery = true)
	Optional<Long> findDeviceId(@Param("taskId") Long taskId);

	// 기기를 잠근 뒤에도 같은 기기의 실행 가능한 작업인지 확인하고 작업 행을 잠근다.
	@Query(value = """
			SELECT * FROM push_delivery_tasks
			WHERE id = :taskId AND push_device_id = :deviceId
			  AND stopped_at IS NULL AND next_attempt_at <= :cutoff
			FOR UPDATE SKIP LOCKED
			""", nativeQuery = true)
	Optional<PushDeliveryTask> lockDueTask(@Param("taskId") Long taskId, @Param("deviceId") Long deviceId,
			@Param("cutoff") LocalDateTime cutoff);
}
