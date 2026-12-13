package com.keepit.rental.entity;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 대여 상태
 */
public enum RentalStatus {

	REQUESTED,
	ACCEPTED,
	HANDED_OVER,
	RECEIVED,
	RETURNED,
	COMPLETED,
	REJECTED,
	EXPIRED,
	INVALIDATED,
	CANCELED;

	/** 쿼리 조건에 사용할 수 있는 수정 불가 진행 중 상태 집합. */
	public static final Set<RentalStatus> IN_PROGRESS;

	static {
		// 상태별 판정을 그대로 사용해 쿼리 조건을 구성한다.
		EnumSet<RentalStatus> statuses = EnumSet.noneOf(RentalStatus.class);
		for (RentalStatus status : values()) {
			if (status.isInProgress()) {
				statuses.add(status);
			}
		}

		// 조회 조건을 호출자가 바꿀 수 없도록 집합을 감싼다.
		IN_PROGRESS = Collections.unmodifiableSet(statuses);
	}

	/**
	 * 진행 중 거래는 옷 주인이 수락한 뒤 반납을 확인해 {@link #COMPLETED}로 바꾸기 전까지다.
	 * 새 상태를 추가하면 아래 switch에서 진행 중 여부를 정해야 컴파일된다.
	 */
	public boolean isInProgress() {
		return switch (this) {
			case ACCEPTED, HANDED_OVER, RECEIVED, RETURNED -> true;
			case REQUESTED, COMPLETED, REJECTED, EXPIRED, INVALIDATED, CANCELED -> false;
		};
	}

}
