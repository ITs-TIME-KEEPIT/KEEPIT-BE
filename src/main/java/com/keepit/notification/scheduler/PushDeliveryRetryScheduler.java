package com.keepit.notification.scheduler;

import com.keepit.notification.service.PushDeliveryService;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class PushDeliveryRetryScheduler {

	private final PushDeliveryService pushDeliveryService;
	private final Executor pushDeliveryExecutor;
	private final AtomicBoolean running = new AtomicBoolean();

	public PushDeliveryRetryScheduler(PushDeliveryService pushDeliveryService,
			@Qualifier("pushDeliveryExecutor") Executor pushDeliveryExecutor) {
		this.pushDeliveryService = pushDeliveryService;
		this.pushDeliveryExecutor = pushDeliveryExecutor;
	}

	@Scheduled(cron = "${keepit.notification.push-retry-cron}", zone = "Asia/Seoul")
	public void run() {
		// 이전 주기가 대기 중이거나 실행 중이면 큐에 같은 주기를 또 넣지 않는다.
		if (!running.compareAndSet(false, true)) {
			return;
		}

		// 공용 스케줄러 스레드를 오래 점유하지 않도록 실제 처리는 전용 실행기에 맡긴다.
		try {
			pushDeliveryExecutor.execute(this::retryOnExecutor);
		} catch (RejectedExecutionException exception) {
			// 제출이 거절돼도 다음 주기에 다시 시도할 수 있게 표시를 해제한다.
			running.set(false);
			log.warn("푸시 발송 재시도 실행 거절");
		}
	}

	private void retryOnExecutor() {
		try {
			pushDeliveryService.retryDueTasks();
		} catch (RuntimeException exception) {
			// 예외 원문 없이 주기 실패만 기록한다.
			log.error("푸시 발송 재시도 실행 실패");
		} finally {
			running.set(false);
		}
	}
}
