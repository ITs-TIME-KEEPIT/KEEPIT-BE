package com.keepit.report.dto;

import com.keepit.rental.entity.RentalStatus;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.user.entity.User;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/**
 * 운영자가 보는 신고 한 건 (ADM-620).
 *
 * <p>누가 어떤 거래를 왜 신고했는지와 처리 상태를 함께 준다. 연락처는 담지 않는다 —
 * 운영자가 연락할 일이 생기면 거래 상세에서 확인한다.
 */
@Schema(description = "운영자가 보는 신고 한 건")
public record AdminReportResponse(
		@Schema(description = "신고 id", example = "7") Long reportId,

		@Schema(description = "처리 상태. RECEIVED=접수, REVIEWING=검토 중, RESOLVED=종결",
				example = "RECEIVED") ReportStatus status,

		@Schema(description = "신고 유형", example = "DAMAGE_UNWEARABLE") ReportType type,

		@Schema(description = "신고자가 적은 상세 내용. 적지 않았으면 null",
				example = "소매 안쪽이 찢어져 있어요") String content,

		@Schema(description = "신고된 거래 id", example = "12") Long rentalId,

		@Schema(description = "신고 당시가 아니라 지금의 거래 상태", example = "RETURNED") RentalStatus rentalStatus,

		@Schema(description = "신고한 회원 id", example = "3") Long reporterId,

		@Schema(description = "신고한 회원 닉네임. 탈퇴했으면 null", example = "선우") String reporterNickname,

		@Schema(description = "옷 주인 id", example = "3") Long ownerId,

		@Schema(description = "옷 주인 닉네임. 탈퇴했으면 null", example = "선우") String ownerNickname,

		@Schema(description = "빌린 회원 id", example = "5") Long borrowerId,

		@Schema(description = "빌린 회원 닉네임. 탈퇴했으면 null", example = "지연") String borrowerNickname,

		@Schema(description = "신고가 접수된 시각", example = "2026-12-26T14:30:00") LocalDateTime reportedAt,

		@Schema(description = "종결 처리한 시각. 아직 종결 전이면 null",
				example = "2026-12-27T10:00:00") LocalDateTime resolvedAt,

		@Schema(description = "운영자가 남긴 처리 메모", example = "양쪽 확인 후 세탁비 정산 안내함") String adminNote
) {

	public static AdminReportResponse from(Report report) {
		User owner = report.getRental().getOwner();
		User borrower = report.getRental().getBorrower();
		return new AdminReportResponse(
				report.getId(),
				report.getStatus(),
				report.getType(),
				report.getContent(),
				report.getRental().getId(),
				report.getRental().getStatus(),
				report.getReporter().getId(),
				report.getReporter().getNickname(),
				owner.getId(),
				owner.getNickname(),
				borrower.getId(),
				borrower.getNickname(),
				report.getCreatedAt(),
				report.getResolvedAt(),
				report.getAdminNote());
	}

}
