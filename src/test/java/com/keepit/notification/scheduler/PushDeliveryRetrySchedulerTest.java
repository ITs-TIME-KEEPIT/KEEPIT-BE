package com.keepit.notification.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.keepit.image.config.ImageCleanupSchedulingConfig;
import com.keepit.notification.service.PushDeliveryService;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.CronExpression;

@ExtendWith(OutputCaptureExtension.class)
class PushDeliveryRetrySchedulerTest {

	@Test
	@DisplayName("기본 프로필 설정에서 푸시 재시도는 매분 정각에 예약된다")
	void schedulesRetryAtTheStartOfEveryMinute() {
		// 애플리케이션 설정을 적용한 컨텍스트에서 등록된 크론을 읽는다.
		schedulingContext().withPropertyValues("spring.profiles.active=local").run(context -> {
			assertThat(context).hasNotFailed();
			var tasks = context.getBean(ScheduledTaskHolder.class).getScheduledTasks();
			assertThat(tasks).hasSize(1);
			var cron = (CronTask) tasks.iterator().next().getTask();
			assertThat(cron.getExpression()).isEqualTo("0 * * * * *");
			assertThat(CronExpression.parse(cron.getExpression()).next(LocalDateTime.of(2026, 12, 23, 14, 30, 45)))
					.isEqualTo(LocalDateTime.of(2026, 12, 23, 14, 31));
		});
	}

	@Test
	@DisplayName("테스트 프로필에서는 재시도 빈이 있어도 자동 실행을 예약하지 않는다")
	void disablesAutomaticRetryInTestProfile() {
		// 빈이 등록돼 있어도 실제 application-test.yml의 크론 비활성 값이 적용되어야 한다.
		schedulingContext().withPropertyValues("spring.profiles.active=test").run(context -> {
			assertThat(context).hasNotFailed().hasSingleBean(PushDeliveryRetryScheduler.class);
			assertThat(context.getEnvironment().getProperty("keepit.notification.push-retry-cron")).isEqualTo("-");
			assertThat(context.getBean(ScheduledTaskHolder.class).getScheduledTasks()).isEmpty();
		});
	}

	@Test
	@DisplayName("재시도 실행이 실패해도 예외 원문을 남기지 않고 다음 주기를 처리한다")
	void schedulesNextRunAfterFailureWithoutLeakingError(CapturedOutput output) {
		PushDeliveryService service = mock(PushDeliveryService.class);
		doThrow(new IllegalStateException("private retry exception with synthetic-token"))
				.doNothing().when(service).retryDueTasks();
		Queue<Runnable> commands = new ArrayDeque<>();

		// 스케줄러는 직접 발송을 기다리지 않고 전용 실행기에 작업을 넘긴다.
		context(service, commands::add).run(context -> {
			assertThat(context).hasNotFailed();
			var scheduler = context.getBean(PushDeliveryRetryScheduler.class);
			scheduler.run();
			verifyNoInteractions(service);
			assertThat(commands).hasSize(1);
			commands.remove().run();

			// 오류로 끝난 주기가 실행 중 표시를 지워 다음 주기를 실행할 수 있어야 한다.
			scheduler.run();
			assertThat(commands).hasSize(1);
			commands.remove().run();
			verify(service, times(2)).retryDueTasks();
			assertThat(output.getAll()).contains("푸시 발송 재시도 실행 실패")
					.doesNotContain("private retry exception", "synthetic-token");
		});
	}

	@Test
	@DisplayName("이전 주기가 실행 중이면 새 스케줄 호출을 건너뛴다")
	void skipsOverlappingTick() {
		PushDeliveryService service = mock(PushDeliveryService.class);
		Queue<Runnable> commands = new ArrayDeque<>();
		context(service, commands::add).run(context -> {
			var scheduler = context.getBean(PushDeliveryRetryScheduler.class);
			// 첫 재시도 작업이 진행 중인 시점에 다음 스케줄 호출을 재현한다.
			doAnswer(invocation -> {
				scheduler.run();
				assertThat(commands).isEmpty();
				return null;
			}).doNothing().when(service).retryDueTasks();
			scheduler.run();
			assertThat(commands).hasSize(1);
			commands.remove().run();
			verify(service).retryDueTasks();

			// 진행 중 표시가 해제된 뒤의 새 주기는 다시 큐에 들어간다.
			scheduler.run();
			assertThat(commands).hasSize(1);
			commands.remove().run();
			verify(service, times(2)).retryDueTasks();
		});
	}

	private ApplicationContextRunner schedulingContext() {
		// 크론 등록 검증에서는 서비스와 실행기를 대체하고 DB나 실제 발송을 사용하지 않는다.
		return context(mock(PushDeliveryService.class), Runnable::run)
				.withInitializer(new ConfigDataApplicationContextInitializer())
				.withUserConfiguration(ImageCleanupSchedulingConfig.class);
	}

	private ApplicationContextRunner context(PushDeliveryService service, Executor executor) {
		return new ApplicationContextRunner()
				.withUserConfiguration(PushDeliveryRetryScheduler.class)
				.withBean(PushDeliveryService.class, () -> service)
				.withBean("pushDeliveryExecutor", Executor.class, () -> executor);
	}
}
