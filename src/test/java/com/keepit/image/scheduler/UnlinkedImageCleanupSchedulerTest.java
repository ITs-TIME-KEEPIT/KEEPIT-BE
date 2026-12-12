package com.keepit.image.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.keepit.image.service.UnlinkedImageCleanupService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

class UnlinkedImageCleanupSchedulerTest {

	@Test
	@DisplayName("실행 시각은 property로 바꿀 수 있고, 기본값은 매일 04:00(KST)이다")
	void 기본_실행_시각() throws Exception {
		Scheduled scheduled = UnlinkedImageCleanupScheduler.class.getMethod("run").getAnnotation(Scheduled.class);

		assertThat(scheduled.cron()).isEqualTo("${keepit.image.cleanup-cron:0 0 4 * * *}");
		assertThat(scheduled.zone()).isEqualTo("Asia/Seoul");
		// 기본 cron이 하루 한 번 04:00에 도는지
		CronExpression cron = CronExpression.parse("0 0 4 * * *");
		assertThat(cron.next(LocalDateTime.of(2026, 12, 12, 4, 0))).isEqualTo(LocalDateTime.of(2026, 12, 13, 4, 0));
		assertThat(cron.next(LocalDateTime.of(2026, 12, 12, 3, 59))).isEqualTo(LocalDateTime.of(2026, 12, 12, 4, 0));
	}

	@Test
	@DisplayName("정리 중 예외가 나도 스케줄러 밖으로 던지지 않는다(로그만 남김)")
	void 예외를_삼킨다() {
		UnlinkedImageCleanupService service = mock(UnlinkedImageCleanupService.class);
		given(service.cleanUp()).willThrow(new IllegalStateException("DB 오류 가정"));

		assertThatCode(() -> new UnlinkedImageCleanupScheduler(service).run()).doesNotThrowAnyException();
		verify(service).cleanUp();
	}

}
