package com.keepit.report.exception;

import com.keepit.global.exception.BaseException;

/**
 * 문제 신고 규칙 위반 예외. 팀 GlobalExceptionHandler가 BaseException으로 받아 ErrorResponse로 응답한다.
 */
public class ReportException extends BaseException {

	public ReportException(ReportErrorCode errorCode) {
		super(errorCode);
	}

}
