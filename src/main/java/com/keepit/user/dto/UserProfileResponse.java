package com.keepit.user.dto;

import com.keepit.clothing.dto.RegionResponse;
import io.swagger.v3.oas.annotations.media.Schema;

// 회원 ID로 조회할 때 공개하는 네 필드를 설명한다.
public record UserProfileResponse(
		@Schema(description = "조회한 회원의 ID", example = "42")
		Long userId,
		@Schema(description = "회원이 등록한 닉네임", example = "옷장정리중")
		String nickname,
		@Schema(description = "프로필 사진을 조회할 URL. 등록한 사진이 없으면 필드 값은 null이다.",
				nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
		String profileImageUrl,
		@Schema(description = "회원 지역. 현재 모든 회원의 기본 지역은 서울 마포구(ID 14)다. "
				+ "regionId는 지역 ID, sido는 시·도, sigungu는 시·군·구다.")
		RegionResponse region
) {
}
