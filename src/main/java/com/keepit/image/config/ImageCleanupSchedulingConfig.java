package com.keepit.image.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 미연결 사진 정리 스케줄러(#72)를 켜기 위한 설정.
 *
 * <p>image 패키지에 두었지만 {@code @EnableScheduling}은 앱 전체에 적용된다.
 * 다른 패키지에 {@code @Scheduled} 메서드가 생기면 그것도 함께 실행된다(지금은 미연결 사진 정리 하나뿐).
 */
@Configuration
@EnableScheduling
public class ImageCleanupSchedulingConfig {
}
