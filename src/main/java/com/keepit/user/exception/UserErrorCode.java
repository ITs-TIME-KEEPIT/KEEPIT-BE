package com.keepit.user.exception;

import com.keepit.global.response.code.BaseResponseCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements BaseResponseCode {

	PROFILE_UPDATE_FIELD_REQUIRED("USER_400_1", HttpStatus.BAD_REQUEST, "닉네임, 전화번호, 프로필 사진 중 하나 이상을 보내 주세요."),
	INVALID_USER_DELETE_INPUT("USER_400_2", HttpStatus.BAD_REQUEST, "탈퇴 사유를 확인해 주세요."),
	USER_NOT_FOUND("USER_404_1", HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."),

	// 탈퇴 전에 해결해야 할 거래와 신고를 구분해 안내한다.
	USER_DELETE_BLOCKED_BY_RENTAL("USER_409_1", HttpStatus.CONFLICT, "진행 중인 거래가 있어 탈퇴할 수 없습니다."),
	USER_DELETE_BLOCKED_BY_REPORT("USER_409_2", HttpStatus.CONFLICT, "처리 중인 신고가 있어 탈퇴할 수 없습니다."),

	// 연결 해제 실패 시 탈퇴가 롤백되어 같은 로그인 세션으로 다시 요청할 수 있다.
	KAKAO_UNLINK_FAILED("USER_502_1", HttpStatus.BAD_GATEWAY, "카카오 연결을 끊지 못했습니다. 잠시 후 다시 시도해 주세요.");

	private final String code;
	private final HttpStatus httpStatus;
	private final String message;

}
