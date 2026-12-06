package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingStatus;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 내 옷 목록 카드 (MYP-610).
 * 서버는 배지를 정하지 않고 판단 재료만 준다. 어떤 배지를 어떤 순서로 보일지는 프론트가 정한다.
 * 시각은 모두 KST이다.
 *
 * @param thumbnailUrl            대표 사진(임시: 전면 사진 중 sort_order가 가장 작은 것), 없으면 null
 * @param receivedRequestCount    수락 가능한 신청 수(대기 상태이고 응답 마감·받는 날이 지나지 않은 신청)
 * @param pendingResponseDeadline 수락 가능한 신청 중 가장 이른 응답 마감 시각(신청 후 48시간), 없으면 null
 * @param inProgressRentals       진행 중 거래(수락 이후 반납 확인 전) 기간 전부, 시작일 순, 없으면 빈 목록
 * @param lastCompletedAt         가장 최근에 완료된 거래의 완료(반납 확인) 시각, 없으면 null
 */
public record MyClothingCardResponse(
		Long clothesId,
		String thumbnailUrl,
		String title,
		ClothingStatus status,
		long receivedRequestCount,
		LocalDateTime pendingResponseDeadline,
		List<InProgressRental> inProgressRentals,
		LocalDateTime lastCompletedAt
) {

	/** 진행 중 거래 한 건의 대여 기간(받는 날 ~ 돌려주는 날). */
	public record InProgressRental(LocalDate startDate, LocalDate endDate) {
	}

}
