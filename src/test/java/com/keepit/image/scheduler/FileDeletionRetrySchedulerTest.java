package com.keepit.image.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.keepit.image.config.FileDeletionExecutorConfig;
import com.keepit.image.config.ImageCleanupSchedulingConfig;
import com.keepit.image.service.FileDeletionService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.CronExpression;

@ExtendWith(OutputCaptureExtension.class)
class FileDeletionRetrySchedulerTest {

	// 실제 프로필 설정과 스케줄 등록을 확인하되 파일 삭제나 DB 연결은 실행하지 않는다.
	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withInitializer(new ConfigDataApplicationContextInitializer())
			.withUserConfiguration(ImageCleanupSchedulingConfig.class, FileDeletionRetryScheduler.class)
			.withBean(FileDeletionService.class, () -> mock(FileDeletionService.class));

	@Test
	@DisplayName("파일 삭제 전용 실행기를 등록해도 기본 실행기와 스케줄러 자동 설정이 유지된다")
	void keepsDefaultExecutorAndSchedulerWithFileDeletionExecutor() {
		// 실제 Boot 자동 설정과 전용 실행기를 함께 올려 기본 빈을 대체하지 않는지 확인한다.
		contextRunner.withPropertyValues("spring.profiles.active=test")
				.withUserConfiguration(FileDeletionExecutorConfig.class)
				.withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class, TaskSchedulingAutoConfiguration.class))
				.run(context -> {
					assertThat(context).hasBean("fileDeletionExecutor").hasBean("applicationTaskExecutor")
							.hasSingleBean(TaskScheduler.class);
					assertThat(context.getBean("fileDeletionExecutor")).isNotSameAs(context.getBean("applicationTaskExecutor"));
				});
	}

	@Test
	@DisplayName("기본 설정에서는 매 10분 정각마다 파일 삭제를 재시도한다")
	void schedulesEveryTenMinutesByDefault() {
		contextRunner.withPropertyValues("spring.profiles.active=local").run(context -> {
			// 설정 파일과 @Scheduled 기본값을 모두 적용한 뒤 실제 등록된 cron을 읽는다.
			var tasks = context.getBean(ScheduledTaskHolder.class).getScheduledTasks();
			assertThat(tasks).hasSize(1);
			var task = tasks.iterator().next().getTask();
			assertThat(task).isInstanceOf(CronTask.class);
			CronExpression cron = CronExpression.parse(((CronTask) task).getExpression());

			// 한 시간 안의 간격과 다음 시간으로 넘어가는 경계를 함께 확인한다.
			LocalDateTime hour = LocalDateTime.of(2026, 12, 20, 9, 0);
			for (int minute = 0; minute < 60; minute += 10) {
				assertThat(cron.next(hour.plusMinutes(minute))).isEqualTo(hour.plusMinutes(minute + 10));
			}
		});
	}

	@Test
	@DisplayName("test 프로필에서는 재시도 cron이 꺼져 있어 작업을 등록하지 않는다")
	void disablesRetryInTestProfile() {
		contextRunner.withPropertyValues("spring.profiles.active=test").run(context -> {
			// 스케줄러 빈이 빠져 우연히 통과하지 않도록 비활성 설정과 등록 결과를 모두 확인한다.
			assertThat(context).hasSingleBean(FileDeletionRetryScheduler.class);
			assertThat(context.getEnvironment().getProperty("keepit.image.file-deletion-retry-cron")).isEqualTo("-");
			assertThat(context.getBean(ScheduledTaskHolder.class).getScheduledTasks()).isEmpty();
		});
	}

	@Test
	@DisplayName("예외 메시지의 파일 키를 노출하지 않고 다음 주기에도 서비스를 호출한다")
	void retriesOnNextRunAfterFailure(CapturedOutput output) {
		// 첫 실행에만 파일 키가 섞인 예외를 던져 다음 호출이 가능한지 확인한다.
		String key = "profiles/private-retry-scheduler-key.jpg";
		var service = mock(FileDeletionService.class);
		doThrow(new IllegalStateException("저장소 오류 " + key)).doNothing().when(service).retryDueTasks();
		var scheduler = new FileDeletionRetryScheduler(service);

		assertThatCode(scheduler::run).doesNotThrowAnyException();
		assertThatCode(scheduler::run).doesNotThrowAnyException();
		verify(service, times(2)).retryDueTasks();
		assertThat(output.getAll()).doesNotContain(key);
	}
}
