package com.keepit.notification.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
public class PushDeliveryExecutorConfig {

	// 기본 애플리케이션 실행기는 유지하고 푸시 발송에서만 이 실행기를 명시적으로 사용한다.
	@Bean(defaultCandidate = false)
	ThreadPoolTaskExecutor pushDeliveryExecutor() {
		// 발송으로 추가 점유하는 DB 연결을 한 개로 묶는다.
		var executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(1);
		executor.setThreadNamePrefix("push-delivery-");
		executor.setDaemon(true);

		// 큐가 차거나 종료 중이면 요청 스레드에서 발송하지 않고 DB의 대기 작업으로 남긴다.
		executor.setQueueCapacity(64);
		executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
		executor.setStrictEarlyShutdown(true);
		executor.setWaitForTasksToCompleteOnShutdown(false);
		return executor;
	}
}
