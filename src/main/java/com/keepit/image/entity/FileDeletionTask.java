package com.keepit.image.entity;

import com.keepit.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 트랜잭션 커밋 후에도 삭제할 파일과 재시도 상태를 찾을 수 있도록 보관한다. */
@Getter
@Entity
@Table(name = "file_deletion_tasks")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FileDeletionTask extends BaseTimeEntity {

	// 커밋 직후 한 번 시도하고 실패하면 네 번까지 간격을 늘려 다시 시도한다.
	private static final List<Integer> RETRY_DELAYS_MINUTES = List.of(10, 20, 40, 80);

	public enum AttemptResult {
		SUCCEEDED, RETRY_SCHEDULED, STOPPED
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 같은 파일의 삭제 요청이 중복으로 쌓이지 않도록 키마다 한 건만 둔다.
	@Column(name = "image_key", nullable = false, unique = true)
	private String imageKey;

	// 커밋 직후의 첫 시도를 포함해 지금까지 실패한 횟수를 기록한다.
	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	// 아직 한 번도 시도하지 않은 작업은 등록 시각부터 실행할 수 있다.
	@Column(name = "next_attempt_at", nullable = false)
	private LocalDateTime nextAttemptAt;

	// 중단 시각이 기록된 작업은 다음 시도 시각이 지나도 자동 재시도에서 제외한다.
	@Column(name = "stopped_at")
	private LocalDateTime stoppedAt;

	// 최초 시도 전에도 작업을 찾을 수 있도록 등록할 때 실행 예정 시각을 함께 저장한다.
	public FileDeletionTask(String imageKey, LocalDateTime nextAttemptAt) {
		this.imageKey = imageKey;
		this.nextAttemptAt = nextAttemptAt;
	}

	public AttemptResult recordAttempt(boolean deleted, LocalDateTime now) {
		// 성공한 작업은 행을 삭제하므로 다음 시각을 예약하지 않는다.
		if (deleted) {
			return AttemptResult.SUCCEEDED;
		}

		// 다섯 번째 실패부터는 운영자가 원인을 확인할 수 있도록 중단 시각을 남긴다.
		attemptCount++;
		if (attemptCount > RETRY_DELAYS_MINUTES.size()) {
			// 원인 해결 후 운영자가 attempt_count = 0, stopped_at = NULL로 초기화하고
			// next_attempt_at을 재개 시각(보통 현재)으로 설정하면 그 시각 이후 첫 스케줄에서 다시 처리한다.
			stoppedAt = now;
			return AttemptResult.STOPPED;
		}

		// 늦게 실행된 작업도 실제 실패한 시각부터 다음 재시도까지의 간격을 보장한다.
		nextAttemptAt = now.plusMinutes(RETRY_DELAYS_MINUTES.get(attemptCount - 1));
		return AttemptResult.RETRY_SCHEDULED;
	}
}
