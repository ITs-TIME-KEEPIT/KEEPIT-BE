package com.keepit.auth.exception;

import com.keepit.global.response.code.BaseResponseCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements BaseResponseCode {

	INVALID_KAKAO_TOKEN_INPUT("AUTH_400_1", HttpStatus.BAD_REQUEST, "카카오 액세스 토큰을 입력해 주세요."),
	INVALID_NICKNAME("AUTH_400_2", HttpStatus.BAD_REQUEST, "닉네임은 한글·영문·숫자로 2~10자를 입력해 주세요."),
	INVALID_PHONE("AUTH_400_3", HttpStatus.BAD_REQUEST, "전화번호는 0부터 9까지의 숫자 1~20자리로 입력해 주세요."),
	INVALID_REFRESH_TOKEN_INPUT("AUTH_400_4", HttpStatus.BAD_REQUEST, "KEEPIT 리프레시 토큰을 입력해 주세요."),
	// 앱이 같은 프로필 화면에서 두 필수 동의를 다시 요청할 수 있게 한다.
	REQUIRED_AGREEMENT_MISSING("AUTH_400_5", HttpStatus.BAD_REQUEST, "서비스 이용약관과 개인정보 처리방침에 모두 동의해 주세요."),
	INVALID_SIGNUP_TOKEN("AUTH_401_2", HttpStatus.UNAUTHORIZED, "프로필 등록을 위해 다시 로그인해 주세요."),
	INVALID_REFRESH_TOKEN("AUTH_401_3", HttpStatus.UNAUTHORIZED, "유효하지 않은 리프레시 토큰입니다. 다시 로그인해 주세요."),
	NICKNAME_TAKEN("AUTH_409_2", HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다. 다른 닉네임을 입력해 주세요."),
	PROFILE_COMPLETED("AUTH_409_1", HttpStatus.CONFLICT, "이미 등록을 완료했습니다. 다시 로그인해 주세요."),
	KAKAO_AUTH_FAILED("AUTH_401_1", HttpStatus.UNAUTHORIZED, "카카오 인증에 실패했습니다."),
	PROFILE_REQUIRED("AUTH_403_2", HttpStatus.FORBIDDEN, "서비스를 이용하려면 프로필 등록을 완료해 주세요."),
	SUSPENDED("AUTH_403_1", HttpStatus.FORBIDDEN, "정지된 회원입니다."),
	KAKAO_UNAVAILABLE("AUTH_502_1", HttpStatus.BAD_GATEWAY, "카카오 서버와 통신하지 못했습니다.");

	private final String code;
	private final HttpStatus httpStatus;
	private final String message;

}
