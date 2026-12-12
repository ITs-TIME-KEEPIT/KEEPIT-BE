package com.keepit.image.scheduler;

import com.keepit.image.service.UnlinkedImageCleanupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 미연결 사진 정리를 하루 한 번 새벽에 실행한다(#72).
 *
 * <p>실행 시각은 {@code keepit.image.cleanup-cron}으로 바꿀 수 있고 기본값은 매일 04:00(KST)이다.
 * 테스트 설정에서는 "-"로 꺼 둔다. 서버가 1대라 중복 실행 방지(ShedLock 등)는 두지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnlinkedImageCleanupScheduler {

	static final String CRON = "${keepit.image.cleanup-cron:0 0 4 * * *}";
	static final String ZONE = "Asia/Seoul";

	private final UnlinkedImageCleanupService cleanupService;

	@Scheduled(cron = CRON, zone = ZONE)
	public void run() {
		// 실패해도 다음 실행에 영향이 없도록 예외를 로그로 남기고 끝낸다
		try {
			UnlinkedImageCleanupService.Result result = cleanupService.cleanUp();
			log.info("미연결 이미지 정리 완료: deleted={}, fileFailures={}, batches={}",
					result.deletedCount(), result.fileFailureCount(), result.batchCount());
		} catch (RuntimeException exception) {
			log.error("미연결 이미지 정리 실패", exception);
		}
	}

}
