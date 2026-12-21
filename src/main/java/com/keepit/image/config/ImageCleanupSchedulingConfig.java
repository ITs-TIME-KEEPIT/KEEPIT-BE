package com.keepit.image.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 미연결 사진 정리(#72)와 파일 삭제 재시도(#83)를 위한 스케줄링 설정.
 *
 * <p>image 패키지에 두었지만 {@code @EnableScheduling}은 앱 전체에 적용된다.
 * 대여 신청 자동 만료 등 다른 패키지의 {@code @Scheduled} 메서드도 함께 실행된다.
 */
@Configuration
@EnableScheduling
public class ImageCleanupSchedulingConfig {
}
