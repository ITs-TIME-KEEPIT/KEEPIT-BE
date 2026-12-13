package com.keepit.user.dto;

import com.keepit.clothing.dto.RegionResponse;

public record UserProfileResponse(
		Long userId,
		String nickname,
		String profileImageUrl,
		RegionResponse region
) {
}
