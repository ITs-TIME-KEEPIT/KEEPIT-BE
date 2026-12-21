package com.keepit.image.entity;

import com.keepit.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 트랜잭션 커밋 후에도 삭제할 파일과 재시도 상태를 찾을 수 있도록 보관한다. */
@Getter
@Entity
@Table(name = "file_deletion_tasks")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FileDeletionTask extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 같은 파일의 삭제 요청이 중복으로 쌓이지 않도록 키마다 한 건만 둔다.
	@Column(name = "image_key", nullable = false, unique = true)
	private String imageKey;

	// 중단 시각이 기록된 작업은 다음 시도 시각이 지나도 자동 재시도에서 제외한다.
	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	@Column(name = "next_attempt_at", nullable = false)
	private LocalDateTime nextAttemptAt;

	@Column(name = "stopped_at")
	private LocalDateTime stoppedAt;

	// 최초 시도 전에도 작업을 찾을 수 있도록 등록할 때 실행 예정 시각을 함께 저장한다.
	public FileDeletionTask(String imageKey, LocalDateTime nextAttemptAt) {
		this.imageKey = imageKey;
		this.nextAttemptAt = nextAttemptAt;
	}
}
