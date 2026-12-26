package com.keepit.report.entity;

/**
 * 신고 처리 상태.
 *
 * <p>접수(RECEIVED) → 검토 중(REVIEWING) → 종결(RESOLVED) 한 방향으로만 간다.
 * 처리 중(접수·검토 중)인 신고가 있으면 거래 양쪽 회원이 탈퇴할 수 없으므로
 * (UserRentalCleanupService), 종결은 탈퇴 차단을 푸는 의미도 가진다.
 */
public enum ReportStatus {

	RECEIVED,
	REVIEWING,
	RESOLVED;

	/**
	 * 지금 상태에서 {@code next}로 옮길 수 있는지.
	 *
	 * <p>종결된 신고는 더 옮기지 않는다. 종결과 함께 탈퇴 차단이 풀리므로, 되돌리면
	 * 이미 탈퇴한 회원의 신고가 다시 처리 중이 되어 앞뒤가 맞지 않는다.
	 */
	public boolean canMoveTo(ReportStatus next) {
		return switch (this) {
			case RECEIVED -> next == REVIEWING || next == RESOLVED;
			case REVIEWING -> next == RESOLVED;
			case RESOLVED -> false;
		};
	}

}
