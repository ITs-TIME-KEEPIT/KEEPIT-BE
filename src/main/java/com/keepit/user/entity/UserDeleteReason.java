package com.keepit.user.entity;

import com.keepit.global.exception.BaseException;
import com.keepit.user.exception.UserErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum UserDeleteReason {

	NO_DESIRED_CLOTHES("원하는 옷이 없어요"),
	RENTAL_PROCESS_DIFFICULT("거래 과정이 번거로워요"),
	USING_ANOTHER_SERVICE("다른 서비스를 써요"),
	ETC("기타");

	private static final int MAX_DETAIL_LENGTH = 500;
	private final String label;

	public static UserDeleteReason fromCode(String code) {
		// 사유를 고르지 않으면 별도 기록을 만들지 않는다.
		if (code == null) {
			return null;
		}
		// 대소문자와 공백까지 일치하는 코드만 허용한다.
		for (UserDeleteReason reason : values()) {
			if (reason.name().equals(code)) {
				return reason;
			}
		}
		throw new BaseException(UserErrorCode.INVALID_USER_DELETE_INPUT);
	}

	public String normalizeDetail(String detail) {
		// 기타가 아니면 직접 입력은 길이와 관계없이 무시한다.
		if (this != ETC || detail == null) {
			return null;
		}

		// 양끝 공백을 제거한 뒤 유니코드 코드포인트 기준으로 길이를 검사한다.
		String stripped = detail.strip();
		if (stripped.codePointCount(0, stripped.length()) > MAX_DETAIL_LENGTH) {
			throw new BaseException(UserErrorCode.INVALID_USER_DELETE_INPUT);
		}
		// 공백만 입력한 경우에는 직접 입력 내용을 남기지 않는다.
		return stripped.isEmpty() ? null : stripped;
	}
}
