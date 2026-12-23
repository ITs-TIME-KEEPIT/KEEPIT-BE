package com.keepit.image.service;

import com.keepit.global.s3.FileUploader;
import com.keepit.image.entity.FileDeletionTask;
import com.keepit.image.entity.FileDeletionTask.AttemptResult;
import com.keepit.image.repository.FileDeletionTaskRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** 파일 삭제는 원래 트랜잭션이 커밋된 뒤에만 실행하고, 실패한 작업은 DB에 남긴다. */
@Slf4j
@Service
public class FileDeletionService {

	private final FileDeletionTaskRepository tasks;
	private final FileUploader uploader;
	private final TransactionTemplate taskTransaction;
	private final Clock clock;
	private final Executor fileDeletionExecutor;

	public FileDeletionService(FileDeletionTaskRepository tasks, FileUploader uploader,
			PlatformTransactionManager transactionManager, Clock clock,
			@Qualifier("fileDeletionExecutor") Executor fileDeletionExecutor) {
		this.tasks = tasks;
		this.uploader = uploader;
		this.clock = clock;
		this.fileDeletionExecutor = fileDeletionExecutor;

		// 첫 시도와 재시도 모두 한 파일의 실패가 다른 파일에 영향을 주지 않도록 트랜잭션을 분리한다.
		this.taskTransaction = new TransactionTemplate(transactionManager);
		this.taskTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.taskTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void register(Collection<String> imageKeys) {
		// 빈 키와 중복 키를 걸러 파일마다 삭제 작업을 하나만 만든다.
		LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
		List<FileDeletionTask> pending = imageKeys.stream()
				.filter(StringUtils::hasText)
				.distinct()
				.map(key -> new FileDeletionTask(key, now))
				.toList();
		// 삭제할 파일이 없으면 커밋 후 실행할 작업도 등록하지 않는다.
		if (pending.isEmpty()) {
			return;
		}
		// 파일 삭제 작업도 탈퇴와 함께 커밋되도록 저장하고 첫 시도에 쓸 ID를 모은다.
		List<Long> ids = tasks.saveAll(pending).stream()
				.map(task -> Objects.requireNonNull(task.getId(), "저장된 파일 삭제 작업의 ID가 없습니다"))
				.toList();

		// 롤백 시에는 파일을 보존하고, 커밋 직후 서버가 내려가도 대기 행은 재시도 대상에 남는다.
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				// 요청 스레드가 원래 DB 연결을 반납할 수 있도록 첫 삭제는 전용 스레드에 맡긴다.
				try {
					fileDeletionExecutor.execute(() -> processTasks(ids, now));
				} catch (RejectedExecutionException exception) {
					// 이미 커밋된 작업은 스케줄러가 처리하므로 파일 키와 예외 원문 없이 건수만 남긴다.
					log.warn("파일 삭제 실행 거절, 다음 실행에서 재시도: taskCount={}", ids.size());
				}
			}
		});
	}

	public void retryDueTasks() {
		// 실행을 시작할 때 기한이 된 작업만 모아 이번 주기에는 각 행을 최대 한 번 처리한다.
		LocalDateTime now = LocalDateTime.now(clock);
		processTasks(tasks.findDueIds(now), now);
	}

	private void processTasks(List<Long> ids, LocalDateTime cutoff) {
		// 파일마다 트랜잭션을 분리해 한 작업이 실패해도 나머지 작업을 계속 처리한다.
		List<String> stoppedIds = new ArrayList<>();
		for (Long id : ids) {
			try {
				// 다른 실행이 잠근 작업과 아직 재시도할 때가 아닌 작업은 건너뛴다.
				AttemptResult result = taskTransaction.execute(status ->
						tasks.lockDueById(id, cutoff).map(this::attemptDeletion).orElse(null));
				if (result == AttemptResult.STOPPED) {
					stoppedIds.add(id.toString());
				}
			} catch (RuntimeException exception) {
				// DB 처리 실패도 이미 커밋한 요청과 다른 파일에 영향을 주지 않게 하고 예외 원문은 남기지 않는다.
				log.error("파일 삭제 작업 처리 실패, 다음 실행에서 재시도: taskId={}", id);
			}
		}

		// 중단 상태가 실제로 커밋된 작업의 ID와 건수만 운영자에게 알린다.
		if (!stoppedIds.isEmpty()) {
			// 원인 해결 후 운영자가 해당 ID의 attempt_count = 0, stopped_at = NULL로 초기화하고
			// next_attempt_at을 재개 시각(보통 현재)으로 설정하면 그 시각 이후 첫 스케줄에서 다시 처리한다.
			log.error("파일 삭제 재시도 중단: taskId={}, stoppedCount={}", String.join(",", stoppedIds), stoppedIds.size());
		}
	}

	private AttemptResult attemptDeletion(FileDeletionTask task) {
		// 이미 없는 파일은 저장소에서 성공으로 처리한다. 실패 예외에는 파일 키가 포함될 수 있다.
		boolean deleted;
		try {
			uploader.delete(task.getImageKey());
			deleted = true;
		} catch (RuntimeException exception) {
			deleted = false;
		}

		// 성공한 행만 지우고 실패한 행의 변경 사항은 커밋 시 반영한다.
		AttemptResult result = task.recordAttempt(deleted, LocalDateTime.now(clock));
		if (result == AttemptResult.SUCCEEDED) {
			tasks.delete(task);
		}
		return result;
	}
}
