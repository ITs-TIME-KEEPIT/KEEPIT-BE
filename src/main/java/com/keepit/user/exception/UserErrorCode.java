package com.keepit.user.exception;

import com.keepit.global.response.code.BaseResponseCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements BaseResponseCode {

	PROFILE_UPDATE_FIELD_REQUIRED("USER_400_1", HttpStatus.BAD_REQUEST, "닉네임, 전화번호, 프로필 사진 중 하나 이상을 보내 주세요."),
	USER_NOT_FOUND("USER_404_1", HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다.");

	private final String code;
	private final HttpStatus httpStatus;
	private final String message;

}
