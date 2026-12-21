package com.keepit.image;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

public final class FileDeletionTestSupport {

	private FileDeletionTestSupport() {
	}

	public static void awaitFileDeletions(Executor executor) {
		// 단일 스레드 큐의 끝에 표시를 넣어 앞서 제출된 삭제와 트랜잭션 종료까지 기다린다.
		var completed = new CompletableFuture<Void>();
		executor.execute(() -> completed.complete(null));
		await().alias("커밋 후 파일 삭제 완료").pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(20))
				.atMost(Duration.ofSeconds(10)).until(completed::isDone);
	}
}
