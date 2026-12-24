package com.keepit.global.swagger;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.exception.ImageErrorCode;
import com.keepit.notification.exception.NotificationErrorCode;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.user.exception.UserErrorCode;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * API가 반환하는 오류 코드를 선언해 상태별 OpenAPI 응답을 생성한다.
 * 자바 어노테이션은 인터페이스 배열을 속성으로 받을 수 없으므로 새 도메인 enum은 별도 속성으로 추가한다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ApiErrorCodes {

	AuthErrorCode[] auth() default {};

	ImageErrorCode[] image() default {};

	ErrorResponseCode[] global() default {};

	// 회원 조회 오류를 문서에 포함할 API에서만 선언한다.
	UserErrorCode[] user() default {};

	// 대여 신청과 수락에서 확인한 참여자 상태 오류를 문서에 포함한다.
	RentalErrorCode[] rental() default {};

	// 푸시 기기 등록 오류를 코드별 응답 예시에 포함한다.
	NotificationErrorCode[] notification() default {};

	// 같은 오류 코드라도 API마다 발생 상황과 앱의 다음 동작을 다르게 안내할 수 있다.
	Detail[] details() default {};

	@interface Detail {

		String code();

		String summary() default "";

		String description() default "";
	}
}
