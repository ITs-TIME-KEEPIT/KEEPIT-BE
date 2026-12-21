package com.keepit.image.scheduler;

import com.keepit.image.service.FileDeletionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 커밋 직후 실행을 놓쳤거나 삭제에 실패한 파일을 기본 10분마다 다시 확인한다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileDeletionRetryScheduler {

	private final FileDeletionService service;

	@Scheduled(cron = "${keepit.image.file-deletion-retry-cron}", zone = "Asia/Seoul")
	public void run() {
		// 조회 오류가 나도 다음 주기에 다시 실행하고 파일 키가 섞일 수 있는 예외 원문은 남기지 않는다.
		try {
			service.retryDueTasks();
		} catch (RuntimeException exception) {
			log.error("파일 삭제 재시도 실행 실패");
		}
	}
}
