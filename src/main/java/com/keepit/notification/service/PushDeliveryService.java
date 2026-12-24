package com.keepit.notification.service;

import com.keepit.notification.entity.Notification;
import com.keepit.notification.entity.PushDeliveryTask;
import com.keepit.notification.entity.PushDevice;
import com.keepit.notification.push.PushMessage;
import com.keepit.notification.push.PushMessageFactory;
import com.keepit.notification.push.PushSendResult;
import com.keepit.notification.push.PushSender;
import com.keepit.notification.repository.PushDeliveryTaskRepository;
import com.keepit.notification.repository.PushDeviceRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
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

@Slf4j
@Service
public class PushDeliveryService {

	// 이 시간 안에 발송 성공이 있으면 키·프로젝트·메시지 형식이 정상이라고 보고 토큰 거절을 기기 문제로 판단한다.
	static final Duration TOKEN_CLEANUP_PROOF_WINDOW = Duration.ofHours(24);

	private final PushDeviceRepository pushDeviceRepository;
	private final PushDeliveryTaskRepository taskRepository;
	private final PushSender pushSender;
	private final Clock clock;
	private final Executor pushDeliveryExecutor;
	private final TransactionTemplate taskTransaction;
	// 서버 재시작 뒤에는 성공 기록이 없어 첫 성공 전까지 토큰 거절로 기기를 지우지 않는다.
	private final AtomicReference<Instant> lastSentAt = new AtomicReference<>();

	public PushDeliveryService(PushDeviceRepository pushDeviceRepository, PushDeliveryTaskRepository taskRepository,
			PushSender pushSender, PlatformTransactionManager transactionManager, Clock clock,
			@Qualifier("pushDeliveryExecutor") Executor pushDeliveryExecutor) {
		this.pushDeviceRepository = pushDeviceRepository;
		this.taskRepository = taskRepository;
		this.pushSender = pushSender;
		this.clock = clock;
		this.pushDeliveryExecutor = pushDeliveryExecutor;

		// 한 작업의 롤백이 같은 주기의 다른 작업을 막지 않도록 발송 트랜잭션을 분리한다.
		taskTransaction = new TransactionTemplate(transactionManager);
		taskTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		taskTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void register(Notification notification) {
		// 발송할 수 없는 환경에서는 알림만 보관한다.
		if (!pushSender.isEnabled()) {
			return;
		}

		// 기기 조회와 작업 저장 사이에 로그아웃이 기기를 지우지 못하도록 공유 잠금을 유지한다.
		List<PushDevice> devices = pushDeviceRepository.lockAllByUserIdForShare(notification.getUser().getId());
		if (devices.isEmpty()) {
			return;
		}

		// 알림과 함께 기기별 작업을 커밋하고, 전용 실행기에 전달할 ID만 모은다.
		LocalDateTime now = localTime(clock.instant());
		List<PushDeliveryTask> tasks = devices.stream()
				.map(device -> PushDeliveryTask.create(notification, device, now))
				.toList();
		List<Long> taskIds = taskRepository.saveAll(tasks).stream()
				.map(task -> Objects.requireNonNull(task.getId(), "저장된 푸시 발송 작업의 ID가 없습니다"))
				.toList();

		// 원래 요청의 커밋을 확인한 뒤 첫 발송을 별도 스레드에 맡긴다.
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				try {
					pushDeliveryExecutor.execute(() -> {
						if (pushSender.isEnabled()) {
							processTasks(taskIds, now);
						}
					});
				} catch (RejectedExecutionException exception) {
					// 거절된 작업은 이미 DB에 있으므로 실패 횟수는 늘리지 않고 건수만 기록한다.
					log.warn("푸시 발송 실행 거절, 다음 주기에서 재시도: taskCount={}", taskIds.size());
				}
			}
		});
	}

	public void retryDueTasks() {
		// 발송이 꺼진 동안에는 기존 대기 작업을 그대로 보존한다.
		if (!pushSender.isEnabled()) {
			return;
		}

		// 주기 시작 시점에 실행할 ID만 한 번 읽어 같은 주기에 다시 실패한 작업을 반복하지 않는다.
		LocalDateTime cutoff = localTime(clock.instant());
		processTasks(taskRepository.findDueIds(cutoff), cutoff);
	}

	private void processTasks(List<Long> taskIds, LocalDateTime cutoff) {
		List<Long> stoppedTaskIds = new ArrayList<>();
		for (Long taskId : taskIds) {
			try {
				// 트랜잭션이 끝난 뒤 중단된 작업만 모은다.
				if (Boolean.TRUE.equals(taskTransaction.execute(status -> processTask(taskId, cutoff)))) {
					stoppedTaskIds.add(taskId);
				}
			} catch (RuntimeException exception) {
				// 작업 처리나 커밋에 실패해도 예외 원문 없이 ID만 기록하고 뒤의 작업을 계속 처리한다.
				log.error("푸시 발송 작업 처리 실패: taskId={}", taskId);
			}
		}

		// 운영자가 확인할 수 있도록 중단이 커밋된 작업의 ID와 건수를 한 줄로 남긴다.
		if (!stoppedTaskIds.isEmpty()) {
			log.error("푸시 발송 재시도 중단: taskIds={}, stoppedCount={}", stoppedTaskIds, stoppedTaskIds.size());
		}
	}

	private boolean processTask(Long taskId, LocalDateTime cutoff) {
		// 기기 ID만 먼저 읽은 뒤 기기 행부터 공유 잠금해 로그아웃 및 계정 전환과 잠금 순서를 맞춘다.
		PushDevice device = taskRepository.findDeviceId(taskId)
				.flatMap(pushDeviceRepository::lockByIdForShareSkippingLocked)
				.orElse(null);
		if (device == null) {
			return false;
		}

		// 이미 사라졌거나 실행 대상이 바뀌었거나 다른 실행이 잠근 작업은 건너뛴다.
		PushDeliveryTask task = taskRepository.lockDueTask(taskId, device.getId(), cutoff).orElse(null);
		if (task == null) {
			return false;
		}

		// 알림 수신자와 기기 소유자가 달라졌으면 기존 작업을 보내지 않고 제거한다.
		Notification notification = task.getNotification();
		if (!notification.getUser().getId().equals(device.getUser().getId())) {
			taskRepository.delete(task);
			return false;
		}

		// 소유권을 확인한 기기를 공유 잠금한 채 발송해, 발송이 끝나기 전에는 소유자가 바뀌지 않게 한다.
		PushMessage message = PushMessageFactory.create(notification);
		return applyResult(task, device, send(device.getToken(), message));
	}

	private PushSendResult send(String token, PushMessage message) {
		try {
			return pushSender.send(token, message);
		} catch (RuntimeException exception) {
			// 발송 경계의 예기치 못한 예외도 원문을 남기지 않고 미분류 실패로 재시도한다.
			return new PushSendResult.RetryableFailure("UNKNOWN", null);
		}
	}

	private boolean applyResult(PushDeliveryTask task, PushDevice device, PushSendResult result) {
		// 성공은 작업만 지우고, 명시적인 등록 해제는 해당 기기와 그 작업을 지운다.
		if (result instanceof PushSendResult.Sent) {
			lastSentAt.set(clock.instant());
			taskRepository.delete(task);
			return false;
		}
		if (result instanceof PushSendResult.Unregistered) {
			deleteDeviceOrTask(task, device);
			return false;
		}

		// 토큰 거절은 최근 성공이 있어 서버 설정이 정상일 때만 기기 문제로 보고 정리한다.
		if (result instanceof PushSendResult.TokenRejected && isServerSetupProven()) {
			deleteDeviceOrTask(task, device);
			return false;
		}

		// 실패 시각은 주기 시작 시각이 아니라 실제 발송 결과를 받은 시각으로 잡는다.
		LocalDateTime failedAt = localTime(clock.instant());
		if (result instanceof PushSendResult.TokenRejected rejected) {
			// 서버 설정 오류일 수 있으므로 기기는 보존하고 해당 작업만 중단한다.
			task.recordFailure(rejected.errorCode(), true, failedAt, null, 0);
		} else if (result instanceof PushSendResult.PermanentFailure failure) {
			task.recordFailure(failure.errorCode(), true, failedAt, null, 0);
		} else {
			PushSendResult.RetryableFailure failure = (PushSendResult.RetryableFailure) result;
			LocalDateTime retryAfter = failure.retryAfter() == null ? null : localTime(failure.retryAfter());
			task.recordFailure(failure.errorCode(), false, failedAt, retryAfter, ThreadLocalRandom.current().nextInt(16));
		}
		return task.getStoppedAt() != null;
	}

	private void deleteDeviceOrTask(PushDeliveryTask task, PushDevice device) {
		// 공유 잠금을 배타 잠금으로 올릴 수 있을 때만 기기를 지운다. 대기 중인 계정 전환 등과 서로
		// 기다리는 교착을 피하려고, 잡지 못하면 현재 작업만 지우고 기기는 다음 발송에서 다시 정리한다.
		if (pushDeviceRepository.lockIdForUpdateSkippingLocked(device.getId()).isPresent()) {
			pushDeviceRepository.deleteDeviceById(device.getId());
		} else {
			taskRepository.delete(task);
		}
	}

	private boolean isServerSetupProven() {
		// 마지막 성공이 증명 기간 안에 있을 때만 참이다.
		Instant sentAt = lastSentAt.get();
		return sentAt != null && !sentAt.isBefore(clock.instant().minus(TOKEN_CLEANUP_PROOF_WINDOW));
	}

	private LocalDateTime localTime(Instant instant) {
		// DATETIME(6) 비교와 저장에 같은 시간대와 정밀도를 사용한다.
		return LocalDateTime.ofInstant(instant, clock.getZone()).truncatedTo(ChronoUnit.MICROS);
	}
}
