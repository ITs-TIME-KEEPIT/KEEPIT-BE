package com.keepit.image.repository;

import com.keepit.image.entity.FileDeletionTask;
import org.springframework.data.jpa.repository.JpaRepository;

/** 파일 삭제 작업과 재시도 상태를 저장한다. */
public interface FileDeletionTaskRepository extends JpaRepository<FileDeletionTask, Long> {
}
