package com.keepit.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

// 조회 시점에 닉네임을 사용할 수 있는지 나타낸다.
public record NicknameAvailabilityResponse(
		@Schema(description = "true이면 사용 가능, false이면 이미 사용 중") boolean available) {}
