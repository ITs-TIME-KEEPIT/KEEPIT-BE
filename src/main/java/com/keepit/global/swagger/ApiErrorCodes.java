package com.keepit.global.swagger;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.exception.ImageErrorCode;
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
}
