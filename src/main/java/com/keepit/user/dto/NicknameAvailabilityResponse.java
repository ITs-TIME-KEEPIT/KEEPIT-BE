package com.keepit.user.dto;

// 조회 시점에 닉네임을 사용할 수 있는지 나타낸다.
public record NicknameAvailabilityResponse(boolean available) {}
