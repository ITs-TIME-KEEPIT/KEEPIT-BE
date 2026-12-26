package com.keepit.notification.repository;

import com.keepit.notification.entity.PushDevice;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 회원의 푸시 수신 기기를 저장한다. */
public interface PushDeviceRepository extends JpaRepository<PushDevice, Long> {

	// 토큰이 동시에 등록돼도 한 행만 두고 기존 행의 생성 시각을 보존한다.
	@Modifying
	@Query(value = """
			INSERT INTO push_devices (user_id, token, last_registered_at, created_at, updated_at)
			VALUES (:userId, :token, :now, :now, :now)
			ON DUPLICATE KEY UPDATE user_id = :userId, last_registered_at = :now, updated_at = :now
			""", nativeQuery = true)
	void upsertRegistration(@Param("userId") Long userId, @Param("token") String token, @Param("now") LocalDateTime now);

	// 기기는 유지하되 이전 소유자의 대기·중단 작업만 제거한다.
	@Modifying
	@Query(value = """
			DELETE t FROM push_delivery_tasks t
			JOIN push_devices d ON d.id = t.push_device_id
			JOIN notifications n ON n.id = t.notification_id
			WHERE d.token = :token AND n.user_id <> :userId
			""", nativeQuery = true)
	void deleteOtherOwnersTasks(@Param("userId") Long userId, @Param("token") String token);

	// 해당 회원의 기기를 한 번에 지우고 발송 작업은 외래 키의 연쇄 삭제로 정리한다.
	@Modifying
	@Query("delete from PushDevice d where d.user.id = :userId")
	void deleteAllByUserId(@Param("userId") Long userId);

	// 작업 등록이 커밋될 때까지 수신자의 기기를 ID 순서로 공유 잠금한다.
	@Query(value = """
			SELECT * FROM push_devices
			WHERE user_id = :userId
			ORDER BY id
			FOR SHARE
			""", nativeQuery = true)
	List<PushDevice> lockAllByUserIdForShare(@Param("userId") Long userId);

	// 발송은 작업보다 기기를 먼저 공유 잠금한다. 대여 트랜잭션의 알림 저장(공유 잠금)은 막지 않고,
	// 계정 전환·로그아웃(배타 잠금)은 발송이 끝날 때까지 기다리게 한다. 배타 잠금 중인 기기는 건너뛴다.
	@Query(value = """
			SELECT * FROM push_devices
			WHERE id = :deviceId
			FOR SHARE SKIP LOCKED
			""", nativeQuery = true)
	Optional<PushDevice> lockByIdForShareSkippingLocked(@Param("deviceId") Long deviceId);

	// 등록 해제된 기기를 지우기 전에 배타 잠금을 시도하고, 다른 트랜잭션이 잡고 있으면 기다리지 않고 빈 값을 돌려준다.
	@Query(value = """
			SELECT id FROM push_devices
			WHERE id = :deviceId
			FOR UPDATE SKIP LOCKED
			""", nativeQuery = true)
	Optional<Long> lockIdForUpdateSkippingLocked(@Param("deviceId") Long deviceId);

	// 기기 상한 정리를 위해 방금 등록한 토큰을 맨 앞에 두고 나머지를 최근 등록 순으로 읽는다.
	// 서버 시각이 기존 등록 시각보다 과거로 돌아가도 방금 등록한 기기가 정리 대상이 되지 않게 한다.
	@Query(value = """
			SELECT id FROM push_devices
			WHERE user_id = :userId
			ORDER BY (token = :token) DESC, last_registered_at DESC, id DESC
			""", nativeQuery = true)
	List<Long> findIdsByUserIdCurrentTokenFirst(@Param("userId") Long userId, @Param("token") String token);

	// 정리 대상 기기를 ID 순으로 배타 잠금하되, 발송 중이라 잠긴 기기는 기다리지 않고 건너뛴다.
	// 후보를 읽은 뒤 다른 회원이 같은 토큰을 등록해 소유자가 바뀐 기기는 잠금 시점의 소유자 조건으로 제외한다.
	@Query(value = """
			SELECT id FROM push_devices
			WHERE id IN (:deviceIds) AND user_id = :userId
			ORDER BY id
			FOR UPDATE SKIP LOCKED
			""", nativeQuery = true)
	List<Long> lockOwnedIdsForUpdateSkippingLocked(@Param("userId") Long userId,
			@Param("deviceIds") Collection<Long> deviceIds);

	// 여러 기기를 한 번에 지우고 그 기기의 작업은 DB의 연쇄 삭제에 맡긴다.
	@Modifying
	@Query("delete from PushDevice d where d.id in :deviceIds")
	void deleteAllByIdIn(@Param("deviceIds") Collection<Long> deviceIds);

	// 등록 해제된 한 기기만 벌크 삭제하고 그 기기의 작업은 DB의 연쇄 삭제에 맡긴다.
	@Modifying
	@Query("delete from PushDevice d where d.id = :deviceId")
	void deleteDeviceById(@Param("deviceId") Long deviceId);
}
