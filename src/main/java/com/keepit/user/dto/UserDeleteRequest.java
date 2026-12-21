package com.keepit.user.dto;

/** 정의되지 않은 사유를 USER_400_2로 처리하기 위해 코드는 문자열로 받는다. */
public record UserDeleteRequest(String reasonCode, String reasonDetail) {

	// 요청이 문자열로 변환되더라도 사유 코드와 직접 입력을 노출하지 않는다.
	@Override
	public String toString() {
		return "[탈퇴 사유 비공개]";
	}
}
