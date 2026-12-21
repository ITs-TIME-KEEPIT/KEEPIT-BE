package com.keepit.rental.dto;

import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 받은 대여 신청 한 건 (RENT-420). 남은 응답 시간은 화면에서 expiresAt으로 계산한다.
 * 휴대폰 번호는 수락 전이라 담지 않는다.
 */
public record ReceivedRentalRequestResponse(
		@Schema(description = "대여 건 id", example = "55")
		Long rentalId,
		@Schema(description = "현재 상태", example = "REQUESTED")
		RentalStatus status,
		@Schema(description = "옷 id", example = "10")
		Long clothingId,
		@Schema(description = "옷 제목", example = "하객룩 원피스")
		String clothingTitle,
		@Schema(description = "신청자 id", example = "2")
		Long borrowerId,
		@Schema(description = "신청자 닉네임. 신청자가 탈퇴한 회원이면 `탈퇴한 회원`으로 표시한다.", example = "대여자")
		String borrowerNickname,
		@Schema(description = "신청자 프로필 사진 키. 신청자가 탈퇴했거나 사진이 없으면 null이다.")
		String borrowerProfileImageKey,
		@Schema(description = "받는 날", example = "2026-11-20")
		LocalDate startDate,
		@Schema(description = "돌려주는 날", example = "2026-11-22")
		LocalDate endDate,
		@Schema(description = "거래 방식", example = "DIRECT")
		TradeMethod tradeMethod,
		@Schema(description = "신청 일시", example = "2026-11-18T10:00:00")
		LocalDateTime requestedAt,
		@Schema(description = "응답 기한(신청 + 48시간). 남은 시간 표시에 쓴다", example = "2026-11-20T10:00:00")
		LocalDateTime expiresAt
) {

	public static ReceivedRentalRequestResponse from(Rental rental) {
		// 신청 이력에는 신청자 ID를 남기고 현재 회원 상태에 맞춰 닉네임과 사진 키를 표시한다.
		return new ReceivedRentalRequestResponse(
				rental.getId(),
				rental.getStatus(),
				rental.getClothing().getId(),
				rental.getClothing().getTitle(),
				rental.getBorrower().getId(),
				RentalMemberDisplay.nickname(rental.getBorrower()),
				RentalMemberDisplay.profileImageKey(rental.getBorrower()),
				rental.getStartDate(),
				rental.getEndDate(),
				rental.getTradeMethod(),
				rental.getRequestedAt(),
				rental.getExpiresAt());
	}

}
