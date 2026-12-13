package com.keepit.user.dto;

import com.keepit.clothing.dto.RegionResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

// 회원 ID로 조회할 때 공개하는 프로필 정보와 활동 집계 기준을 설명한다.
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
		RegionResponse region,
		@Schema(description = "회원 가입 시각. 앱은 `2026.10 가입`처럼 연·월만 표시한다.", example = "2026-10-08T14:30:00")
		LocalDateTime joinedAt,
		@Schema(description = "조회 대상 회원이 올린 옷의 개수. 삭제한 옷은 제외하고 대여 중지한 옷은 포함한다.", example = "3")
		long clothesCount,
		@Schema(description = "조회 대상 회원이 빌렸거나 빌려준 거래 중 진행 중인 건수. ACCEPTED는 옷 주인이 신청을 수락한 상태, "
				+ "HANDED_OVER는 옷 주인이 옷을 전달한 상태, RECEIVED는 대여자가 수령을 확인한 상태, "
				+ "RETURNED는 대여자가 옷을 반납해 옷 주인의 확인을 기다리는 상태다.", example = "2")
		long inProgressRentalCount,
		@Schema(description = "조회 대상 회원이 빌렸거나 빌려준 거래 중 옷 주인이 반납을 확인해 완료된 건수(COMPLETED). "
				+ "거래한 옷을 나중에 삭제해도 포함한다.", example = "5")
		long completedRentalCount
) {
}
