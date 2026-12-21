package com.keepit.image.repository;

import com.keepit.image.entity.FileDeletionTask;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 파일 삭제 작업과 재시도 상태를 저장한다. */
public interface FileDeletionTaskRepository extends JpaRepository<FileDeletionTask, Long> {

	// 대기열 전체를 잠그지 않고 이번 실행 시점에 처리할 작업 ID만 순서대로 모은다.
	@Query("""
			select t.id from FileDeletionTask t
			where t.stoppedAt is null and t.nextAttemptAt <= :now
			order by t.nextAttemptAt, t.id
			""")
	List<Long> findDueIds(@Param("now") LocalDateTime now);

	// 다른 실행이 처리 중인 행은 건너뛰고, 이미 중단되거나 다음 시각으로 미뤄진 행도 제외한다.
	@Query(value = """
			SELECT * FROM file_deletion_tasks
			WHERE id = :id AND stopped_at IS NULL AND next_attempt_at <= :now
			FOR UPDATE SKIP LOCKED
			""", nativeQuery = true)
	Optional<FileDeletionTask> lockDueById(@Param("id") Long id, @Param("now") LocalDateTime now);
}
