package com.keepit.clothing.service;

import com.keepit.rental.entity.RentalStatus;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * clothing 기능이 함께 쓰는 거래 상태 묶음. 대여 파트 코드를 고치지 않고 clothing 쪽 규칙으로 정한다.
 */
public final class ClothingRentalStatuses {

	/**
	 * 진행 중 거래 상태: 수락 이후 주인의 반납 확인(COMPLETED) 전까지.
	 * 옷 삭제를 막고(#52), 내 옷 목록의 진행 중 거래 기간(#53)에 쓴다.
	 * 대여 파트의 RESERVED_STATUSES(날짜를 막는 상태)와 지금은 같지만, 이 규칙은 clothing이 따로 정한다.
	 * 대기 신청(REQUESTED)은 들어가지 않는다(12/06 결정, 수락 차단은 대여 파트에 요청).
	 */
	public static final Set<RentalStatus> IN_PROGRESS = Collections.unmodifiableSet(EnumSet.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED));

	private ClothingRentalStatuses() {
	}

}
