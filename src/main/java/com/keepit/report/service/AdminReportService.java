package com.keepit.report.service;

import com.keepit.report.dto.AdminReportResponse;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.report.repository.ReportRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자의 신고 처리 (ADM-620).
 *
 * <p>1.0에는 운영자 화면이 없어 이 API를 Swagger에서 직접 부르는 것으로 대신한다.
 * 신고를 종결하는 경로가 여기뿐이라는 점이 중요하다 — 처리 중(접수·검토 중)인 신고가
 * 있으면 거래 양쪽 회원이 탈퇴할 수 없으므로(UserRentalCleanupService),
 * 종결이 곧 탈퇴 차단을 푸는 일이다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminReportService {

	private final ReportRepository reportRepository;
	private final Clock clock;

	/**
	 * 신고 목록을 최신순으로 준다.
	 *
	 * @param status 처리 상태로 거르고 싶을 때. null이면 전체
	 */
	public List<AdminReportResponse> getReports(ReportStatus status) {
		return reportRepository.findAllForAdmin(status).stream()
				.map(AdminReportResponse::from)
				.toList();
	}

	/**
	 * 신고 처리 상태를 옮긴다. 옮길 수 있는지는 엔티티가 판단한다.
	 *
	 * <p>운영자 둘이 같은 신고를 동시에 처리할 수 있어 신고 행을 잠그고 읽는다.
	 */
	@Transactional
	public AdminReportResponse updateStatus(Long reportId, ReportStatus status, String adminNote) {
		// 상태를 확인한 뒤 저장하기 전에 다른 운영자가 끼어들지 못하게 행을 잠근다.
		Report report = reportRepository.findByIdForUpdate(reportId)
				.orElseThrow(() -> new ReportException(ReportErrorCode.REPORT_NOT_FOUND));

		// 전이 규칙과 종결 시각 기록은 엔티티가 맡는다.
		report.moveTo(status, adminNote, LocalDateTime.now(clock));
		return AdminReportResponse.from(report);
	}

}
