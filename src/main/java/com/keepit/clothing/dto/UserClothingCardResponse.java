package com.keepit.clothing.dto;

import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 프로필 올린 옷 목록 카드 (BRW-220). 홈 목록 카드(ClothingCardResponse)의 필드 전부에 status와 inProgressRentals를 더했다.
 * 서버는 배지를 정하지 않는다. createdAt은 KST 시각 그대로이며 'n일 전' 표시는 프론트가 한다.
 *
 * @param thumbnailUrl      대표 사진(임시: 전면 사진 중 sort_order가 가장 작은 것), 없으면 null
 * @param inProgressRentals 진행 중 거래(수락 이후 반납 확인 전) 기간 전부, 시작일 순, 없으면 빈 목록
 */
public record UserClothingCardResponse(
		Long clothesId,
		String thumbnailUrl,
		String title,
		ClothingCategory category,
		ClothingSize size,
		RegionResponse region,
		int rentalFee,
		LaundryBy laundryBy,
		boolean deliveryAvailable,
		LocalDateTime createdAt,
		ClothingStatus status,
		List<InProgressRental> inProgressRentals
) {
}
