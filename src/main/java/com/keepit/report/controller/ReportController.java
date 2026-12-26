package com.keepit.report.controller;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.SuccessResponse;
import com.keepit.report.dto.ReportCreateRequest;
import com.keepit.report.dto.ReportIdResponse;
import com.keepit.report.service.ReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 거래 문제 신고 API (TRD-580).
 *
 * <p>현재 사용자는 JWT에서 꺼낸 {@code @AuthenticationPrincipal Long userId} 로 받는다.
 */
@Tag(name = "Report", description = "거래 중 생긴 문제 신고")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ReportController {

	private final ReportService reportService;

	@Operation(summary = "거래 문제 신고 (TRD-580)",
			description = "거래 당사자(옷 주인·대여자)가 거래 중 생긴 문제를 운영자에게 알린다. "
					+ "유형은 하나만 고르고 상세 내용은 선택이지만, 기타(ETC)를 고르면 상세 내용이 필요하다. "
					+ "수락(ACCEPTED)부터 완료(COMPLETED)까지 신고할 수 있고, 같은 거래에 여러 번 넣을 수 있다. "
					+ "신고해도 거래 상태는 바뀌지 않는다. 운영자가 체크포인트 사진을 보고 판단해 양쪽에 알려준다. "
					+ "거래 참여자 중 탈퇴한 회원이 있으면 409를 준다.",
			requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
					content = @Content(mediaType = APPLICATION_JSON_VALUE,
							schema = @Schema(implementation = ReportCreateRequest.class),
							examples = {
									@ExampleObject(name = "WITH_CONTENT", summary = "유형 + 상세 내용", value = """
											{
											  "type": "DAMAGE_UNWEARABLE",
											  "content": "소매 안쪽이 찢어져 있어요"
											}"""),
									@ExampleObject(name = "TYPE_ONLY", summary = "유형만 선택 (상세 내용 생략)", value = """
											{
											  "type": "DELAY"
											}""")
							})))
	@ApiResponse(responseCode = "201", description = "신고 접수 성공", useReturnTypeSchema = true)
	@PostMapping("/rentals/{rentalId}/reports")
	public ResponseEntity<SuccessResponse<ReportIdResponse>> report(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId,
			@Valid @RequestBody ReportCreateRequest request) {
		SuccessResponse<ReportIdResponse> body = SuccessResponse.created(
				reportService.report(userId, rentalId, request.type(), request.content()));
		return ResponseEntity.status(body.getHttpStatus()).body(body);
	}

}
