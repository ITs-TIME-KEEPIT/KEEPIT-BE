package com.keepit.image.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 탈퇴 요청과 분리해 커밋된 파일 삭제 작업의 첫 시도만 실행한다. */
@Configuration(proxyBeanMethods = false)
public class FileDeletionExecutorConfig {

	// 기본 applicationTaskExecutor 자동 설정을 유지하고 파일 삭제에만 명시적으로 주입한다.
	@Bean(defaultCandidate = false)
	ThreadPoolTaskExecutor fileDeletionExecutor() {
		// 첫 삭제가 추가로 점유하는 DB 연결을 한 개로 제한한다.
		var executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(1);
		executor.setThreadNamePrefix("file-deletion-");
		executor.setDaemon(true);

		// 큐가 차거나 종료 중이면 요청 스레드에서 대신 실행하지 않고 DB 작업을 다음 재시도에 맡긴다.
		executor.setQueueCapacity(64);
		executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
		executor.setStrictEarlyShutdown(true);
		executor.setWaitForTasksToCompleteOnShutdown(false);
		return executor;
	}
}
