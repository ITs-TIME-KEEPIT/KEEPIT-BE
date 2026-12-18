package com.keepit.rental.scheduler;

import com.keepit.rental.service.RentalExpiryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 응답 기한이 지난 신청의 자동 만료를 주기적으로 실행한다 (RENT-440).
 *
 * <p>실행 간격은 {@code keepit.rental.expire-cron}으로 바꿀 수 있고 기본값은 10분마다(KST)다.
 * 테스트 설정에서는 "-"로 꺼 둔다. 서버가 1대라 중복 실행 방지(ShedLock 등)는 두지 않는다.
 *
 * <p>{@code @EnableScheduling}은 {@code image} 패키지의 설정이 이미 앱 전체에 켜 두었다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RentalExpiryScheduler {

	static final String CRON = "${keepit.rental.expire-cron:0 */10 * * * *}";
	static final String ZONE = "Asia/Seoul";

	private final RentalExpiryService expiryService;

	@Scheduled(cron = CRON, zone = ZONE)
	public void run() {
		// 실패해도 다음 실행에 영향이 없도록 예외를 로그로 남기고 끝낸다
		try {
			int expiredCount = expiryService.expireOverdueRequests();
			if (expiredCount > 0) {
				log.info("응답 기한 초과 신청 만료 완료: expired={}", expiredCount);
			}
		} catch (RuntimeException exception) {
			log.error("응답 기한 초과 신청 만료 실패", exception);
		}
	}

}
