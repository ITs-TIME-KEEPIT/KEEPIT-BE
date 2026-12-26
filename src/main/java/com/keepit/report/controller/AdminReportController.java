package com.keepit.report.controller;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.SuccessResponse;
import com.keepit.report.dto.AdminReportResponse;
import com.keepit.report.dto.ReportStatusUpdateRequest;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.service.AdminReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 운영자용 신고 처리 API (ADM-620).
 *
 * <p>1.0에는 운영자 화면이 없어 Swagger에서 직접 부르는 것으로 대신한다.
 * {@code /api/v1/admin/**}은 SecurityConfig에서 ADMIN 권한으로 막혀 있고,
 * 권한은 요청마다 DB의 회원 역할을 다시 읽어 판정한다(JwtAuthenticationFilter).
 */
@Tag(name = "Admin Report", description = "운영자의 거래 문제 신고 처리 (ADMIN 전용)")
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminReportController {

	private final AdminReportService adminReportService;

	@Operation(summary = "신고 목록 조회 (ADM-620)",
			description = "접수된 신고를 최신순으로 본다. status를 주면 그 상태만 거른다. "
					+ "ADMIN 권한이 없으면 403. 연락처는 내려가지 않는다.")
	@ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true)
	@GetMapping("/reports")
	public SuccessResponse<List<AdminReportResponse>> getReports(
			@Parameter(description = "처리 상태로 거르기. 생략하면 전체. "
					+ "RECEIVED=접수, REVIEWING=검토 중, RESOLVED=종결", example = "RECEIVED")
			@RequestParam(required = false) ReportStatus status) {
		return SuccessResponse.ok(adminReportService.getReports(status));
	}

	@Operation(summary = "신고 처리 상태 변경 (ADM-620)",
			description = "접수 → 검토 중 → 종결 한 방향으로만 옮길 수 있고, 종결된 신고는 더 바꿀 수 없다(409). "
					+ "**종결하면 그 거래 양쪽 회원의 탈퇴 차단이 풀린다** — 처리 중인 신고가 있는 동안에는 "
					+ "양쪽 모두 탈퇴할 수 없기 때문이다. 처리 메모는 선택이고, 보내지 않으면 기존 메모를 그대로 둔다.",
			requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
					content = @Content(mediaType = APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = ReportStatusUpdateRequest.class),
							examples = {
									@ExampleObject(name = "RESOLVE", summary = "종결 + 메모", value = """
											{
											  "status": "RESOLVED",
											  "adminNote": "양쪽 확인 후 세탁비 정산 안내함"
											}"""),
									@ExampleObject(name = "REVIEW", summary = "검토 중으로만 옮기기", value = """
											{
											  "status": "REVIEWING"
											}""")
							})))
	@ApiResponse(responseCode = "200", description = "변경 성공", useReturnTypeSchema = true)
	@PatchMapping("/reports/{reportId}")
	public SuccessResponse<AdminReportResponse> updateStatus(
			@Parameter(description = "신고 id", example = "7") @PathVariable Long reportId,
			@Valid @RequestBody ReportStatusUpdateRequest request) {
		return SuccessResponse.ok(
				adminReportService.updateStatus(reportId, request.status(), request.adminNote()));
	}

}
