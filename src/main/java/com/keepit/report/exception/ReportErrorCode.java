package com.keepit.report.exception;

import com.keepit.global.response.code.BaseResponseCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 문제 신고 도메인 에러 코드. 응답 code는 팀 규칙대로 REPORT_{HTTP 상태}_{번호}.
 *
 * <p>거래를 찾지 못하거나(404) 당사자가 아닌 경우(403)는 대여 API와 같은 코드를 쓰도록
 * {@code RentalErrorCode}를 그대로 사용한다. 여기에는 신고에만 있는 규칙만 둔다.
 */
@Getter
@RequiredArgsConstructor
public enum ReportErrorCode implements BaseResponseCode {

	REPORT_CONTENT_REQUIRED("REPORT_400_1", HttpStatus.BAD_REQUEST, "기타를 선택하면 어떤 문제인지 적어 주세요."),

	REPORT_STATUS_NOT_REPORTABLE("REPORT_409_1", HttpStatus.CONFLICT, "아직 신고할 수 없는 거래입니다."),

	REPORT_NOT_FOUND("REPORT_404_1", HttpStatus.NOT_FOUND, "신고를 찾을 수 없습니다."),

	REPORT_STATUS_NOT_CHANGEABLE("REPORT_409_2", HttpStatus.CONFLICT,
			"이미 처리가 끝났거나 되돌릴 수 없는 신고입니다.");

	private final String code;
	private final HttpStatus httpStatus;
	private final String message;

}
