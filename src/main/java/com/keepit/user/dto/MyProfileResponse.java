package com.keepit.user.dto;

import com.keepit.clothing.dto.RegionResponse;

public record MyProfileResponse(
		Long userId,
		String nickname,
		String profileImageUrl,
		RegionResponse region,
		String phone,
		long clothesCount,
		long inProgressRentalCount,
		long completedRentalCount
) {
}
