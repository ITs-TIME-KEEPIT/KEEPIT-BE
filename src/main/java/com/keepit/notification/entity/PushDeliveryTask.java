package com.keepit.notification.entity;

import com.keepit.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "push_delivery_tasks")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PushDeliveryTask extends BaseTimeEntity {

	// 첫 네 번의 실패에는 간격을 늘려 재시도하고 다섯 번째에 중단한다.
	private static final List<Integer> RETRY_DELAYS_MINUTES = List.of(1, 2, 4, 8);

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 알림과 수신 기기를 연결해 기기별로 발송 상태를 관리한다.
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "notification_id", nullable = false)
	private Notification notification;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "push_device_id", nullable = false)
	private PushDevice pushDevice;

	// 발송 시도 횟수와 다음 발송 시각을 따로 저장한다.
	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	@Column(name = "next_attempt_at", nullable = false)
	private LocalDateTime nextAttemptAt;

	// 중단 여부와 최근 실패 원인을 시각과 오류 코드로 기록한다.
	@Column(name = "stopped_at")
	private LocalDateTime stoppedAt;

	@Column(name = "last_error_code", length = 50)
	private String lastErrorCode;

	// 새 작업은 지정한 시각부터 첫 발송을 시도할 수 있다.
	public static PushDeliveryTask create(Notification notification, PushDevice pushDevice, LocalDateTime nextAttemptAt) {
		PushDeliveryTask task = new PushDeliveryTask();
		task.notification = notification;
		task.pushDevice = pushDevice;
		task.nextAttemptAt = nextAttemptAt;
		return task;
	}

	public void recordFailure(String errorCode, boolean permanent, LocalDateTime failedAt,
			LocalDateTime retryAfter, int jitterSeconds) {
		// 실제 발송 실패를 한 번 세고 운영자가 확인할 오류 코드를 남긴다.
		attemptCount++;
		lastErrorCode = errorCode;

		// 영구 실패는 즉시 중단하고 재시도 가능한 실패는 횟수 한도에 도달하면 중단한다.
		if (permanent || attemptCount > RETRY_DELAYS_MINUTES.size()) {
			stoppedAt = failedAt;
			return;
		}

		// 기본 간격과 Retry-After 중 늦은 시각에 지연을 더해 여러 작업이 한꺼번에 몰리지 않게 한다.
		LocalDateTime next = failedAt.plusMinutes(RETRY_DELAYS_MINUTES.get(attemptCount - 1));
		if (retryAfter != null && retryAfter.isAfter(next)) {
			next = retryAfter;
		}
		nextAttemptAt = next.plusSeconds(jitterSeconds);
	}
}
