package com.keepit.rental.controller;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.rental.dto.CheckpointPhotoUploadRequest;
import com.keepit.rental.dto.MyRentalRole;
import com.keepit.rental.dto.MyRentalTabsResponse;
import com.keepit.rental.dto.ReceivedRentalRequestResponse;
import com.keepit.rental.dto.RentalAcceptResult;
import com.keepit.rental.dto.RentalAvailabilityResponse;
import com.keepit.rental.dto.RentalCancelRequest;
import com.keepit.rental.dto.RentalCheckpointResponse;
import com.keepit.rental.dto.RentalCreateRequest;
import com.keepit.rental.dto.RentalDetailResponse;
import com.keepit.rental.dto.RentalIdResponse;
import com.keepit.rental.dto.RentalQuoteRequest;
import com.keepit.rental.dto.RentalQuoteResponse;
import com.keepit.rental.dto.RentalRejectRequest;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.service.MyRentalService;
import com.keepit.rental.service.RentalCheckpointService;
import com.keepit.rental.service.RentalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 대여 신청·수락·거절·취소, 거래 상태 전이, 체크포인트 사진, 내 거래 내역 API (RENT-410~450, TRD-501~550, MYP-601).
 *
 * <p>현재 사용자는 JWT에서 꺼낸 {@code @AuthenticationPrincipal Long userId} 로 받는다.
 */
@Tag(name = "Rental", description = "대여 신청·수락·거절·취소, 전달·수령·반납·완료, 거래 상세, 체크포인트 사진, 내 거래 내역")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RentalController {

	private final RentalService rentalService;
	private final RentalCheckpointService checkpointService;
	private final MyRentalService myRentalService;

	@Operation(summary = "대여 가능 일정 조회 (RENT-410)",
			description = "조회 구간 안에서 고를 수 없는 날짜와 사유를 직거래·택배별로 준다. 구간을 안 주면 오늘부터 60일, 최대 92일.")
	@GetMapping("/clothes/{clothesId}/availability")
	public SuccessResponse<RentalAvailabilityResponse> getAvailability(
			@PathVariable Long clothesId,
			@Parameter(description = "조회 시작일 (기본: 오늘)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "조회 종료일 (기본: 시작일 + 59일)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		return SuccessResponse.ok(rentalService.getAvailability(clothesId, from, to));
	}

	@Operation(summary = "대여 신청 비용·조건 확인 (RENT-410)",
			description = "신청과 같은 검증을 거쳐 대여료·택배비·총액·세탁 조건을 계산한다. 저장하지 않는다. "
					+ "택배 거래가 연휴에 걸리면 holidayDeliveryNotice에 안내가 담긴다. 안내일 뿐이라 신청을 막지 않고, 안내를 가져오지 못해도 비용은 그대로 내려간다(holidayDeliveryNotice만 null).")
	@PostMapping("/clothes/{clothesId}/rental-quotes")
	public SuccessResponse<RentalQuoteResponse> quote(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long clothesId,
			@Valid @RequestBody RentalQuoteRequest request) {
		return SuccessResponse.ok(rentalService.quote(userId, clothesId, request.period(), request.tradeMethod()));
	}

	@Operation(summary = "대여 신청 (RENT-410)",
			description = "같은 기간 중복 신청은 허용하고, 이미 수락된 예약과 겹치면 막는다. 48시간 안에 수락되지 않으면 만료. "
					+ "신청 처리 중 신청자가 탈퇴하면 RENTAL_409_8로 거절한다.")
	// 수락과 같은 오류 코드를 쓰지만 신청 시점에는 신청자의 상태를 확인한다.
	@ApiErrorCodes(rental = RentalErrorCode.RENTAL_PARTICIPANT_DELETED, details =
			@ApiErrorCodes.Detail(code = "RENTAL_409_8", summary = "신청자 탈퇴",
					description = "신청 처리 중 신청자가 탈퇴한 경우다. 신청은 저장되지 않는다."))
	@PostMapping("/clothes/{clothesId}/rentals")
	public ResponseEntity<SuccessResponse<RentalIdResponse>> request(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long clothesId,
			@Valid @RequestBody RentalCreateRequest request) {
		Long rentalId = rentalService.request(userId, clothesId, request.period(), request.tradeMethod(),
				request.rulesAgreed());
		SuccessResponse<RentalIdResponse> body = SuccessResponse.created(new RentalIdResponse(rentalId));
		return ResponseEntity.status(body.getHttpStatus()).body(body);
	}

	@Operation(summary = "받은 대여 신청 목록 (RENT-420)", description = "내 옷에 들어온 신청. 옷·상태로 거를 수 있고 최신순.")
	@GetMapping("/users/me/rental-requests")
	public SuccessResponse<List<ReceivedRentalRequestResponse>> getReceivedRequests(
			@AuthenticationPrincipal Long userId,
			@Parameter(description = "특정 옷만 보기") @RequestParam(required = false) Long clothesId,
			@Parameter(description = "특정 상태만 보기 (예: REQUESTED)") @RequestParam(required = false) RentalStatus status) {
		return SuccessResponse.ok(rentalService.getReceivedRequests(userId, clothesId, status));
	}

	@Operation(summary = "내 거래 내역 (MYP-601)",
			description = "탭 이름(BORROWER=빌린 옷, OWNER=빌려준 옷)을 키로 묶어 준다. "
					+ "role 없이 부르면 두 탭의 첫 묶음을 한 번에 주고, role을 주면 그 탭만 준다. "
					+ "다음 묶음은 그 탭의 role과 앞 응답의 nextCursor를 cursor로 함께 보낸다(무한 스크롤). "
					+ "요청하지 않은 탭은 응답에서 빠지고, 탭마다 스크롤 위치가 달라 nextCursor·hasNext도 탭별로 내려간다. "
					+ "모든 상태를 최신 신청순(거래 id 내림차순)으로 주고, 카드를 누르면 거래 상세(GET /rentals/{rentalId})로 들어간다.")
	@ApiResponse(responseCode = "200", description = "내 거래 내역 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					examples = @ExampleObject(name = "SUCCESS_200", value = """
							{
							  "success": true,
							  "timestamp": "2026-12-30 14:30:00",
							  "code": "SUCCESS_200",
							  "httpStatus": 200,
							  "message": "호출에 성공했습니다.",
							  "data": {
							    "BORROWER": {"content": [], "nextCursor": 123, "hasNext": true},
							    "OWNER": {"content": [], "nextCursor": null, "hasNext": false}
							  }
							}
							""")))
	// 커서는 탭마다 따로 움직여서 어느 탭의 다음 묶음인지 알아야 한다.
	@ApiErrorCodes(rental = RentalErrorCode.MY_RENTAL_ROLE_REQUIRED, details =
			@ApiErrorCodes.Detail(code = "RENTAL_400_16", summary = "탭 없는 커서",
					description = "cursor를 보냈는데 role이 없는 경우다. 다음 묶음은 role과 cursor를 함께 보낸다."))
	@GetMapping("/users/me/rentals")
	public SuccessResponse<MyRentalTabsResponse> getMyRentals(
			@AuthenticationPrincipal Long userId,
			@Parameter(description = "탭. 생략하면 두 탭의 첫 묶음을 함께 준다", example = "BORROWER")
			@RequestParam(required = false) MyRentalRole role,
			@Parameter(description = "앞 응답의 nextCursor (마지막으로 받은 rentalId). 처음에는 생략하고, 보낼 때는 role도 함께 보낸다")
			@RequestParam(required = false)
			@Min(value = 1, message = "커서 값이 올바르지 않습니다.") Long cursor,
			@Parameter(description = "한 탭에서 한 번에 받을 개수 (기본 20, 최대 50)")
			@RequestParam(defaultValue = "" + MyRentalService.DEFAULT_PAGE_SIZE)
			@Min(value = 1, message = "페이지 크기가 올바르지 않습니다.")
			@Max(value = MyRentalService.MAX_PAGE_SIZE, message = "페이지 크기가 올바르지 않습니다.") int size) {
		return SuccessResponse.ok(myRentalService.getMyRentals(userId, role, cursor, size));
	}

	@Operation(summary = "대여 신청 수락 (RENT-430, RENT-440)",
			description = "옷 주인만 가능. 기간이 겹치는 다른 신청은 무효(INVALIDATED) 처리된다. "
					+ "옷 주인이나 대여자가 탈퇴하면 RENTAL_409_8로 거절한다.")
	// 수락 시점에는 거래 양쪽의 회원 상태를 확인한다.
	@ApiErrorCodes(rental = RentalErrorCode.RENTAL_PARTICIPANT_DELETED, details =
			@ApiErrorCodes.Detail(code = "RENTAL_409_8", summary = "거래 참여자 탈퇴",
					description = "수락 처리 중 옷 주인이나 대여자가 탈퇴한 경우다. 신청 목록을 다시 조회한다."))
	@PatchMapping("/rentals/{rentalId}/accept")
	public SuccessResponse<RentalAcceptResult> accept(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		return SuccessResponse.ok(rentalService.accept(userId, rentalId));
	}

	@Operation(summary = "대여 신청 거절 (RENT-430)", description = "옷 주인만 가능. 사유가 기타(ETC)면 직접 입력이 필요하다.")
	@PatchMapping("/rentals/{rentalId}/reject")
	public SuccessResponse<Void> reject(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId,
			@Valid @RequestBody RentalRejectRequest request) {
		rentalService.reject(userId, rentalId, request.reason(), request.reasonDetail());
		return SuccessResponse.ok();
	}

	// 번호 공개 기간과 숨김 시점을 거래 상세 사용 규칙으로 안내한다.
	@Operation(summary = "거래 상세 조회 (TRD-501)",
			description = "현재 상태와 다음에 할 일, 단계별 시각을 준다. 거래 당사자만 볼 수 있다. "
					+ "상대 번호는 수락부터 반납까지, 완료 후에는 `phoneHiddenAt`보다 이른 시각에 공개한다. "
					+ "상대가 탈퇴했거나 번호가 없으면 `null`이다.")
	// 같은 완료 거래를 숨김 기한 직전과 정각에 조회한 전체 응답을 예시로 제공한다.
	@ApiResponse(responseCode = "200", description = "거래 상세 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseRentalDetailResponse"),
					examples = {
							@ExampleObject(name = "CONTACT_VISIBLE", summary = "완료 후 번호 공개 기간", value = """
									{
									  "success": true,
									  "timestamp": "2026-11-30 17:59:59",
									  "code": "SUCCESS_200",
									  "httpStatus": 200,
									  "message": "호출에 성공했습니다.",
									  "data": {
									    "rentalId": 1,
									    "status": "COMPLETED",
									    "nextAction": "NONE",
									    "nextActionBy": null,
									    "viewerRole": "BORROWER",
									    "clothingId": 10,
									    "clothingTitle": "하객룩 원피스",
									    "ownerId": 1,
									    "ownerNickname": "주인",
									    "borrowerId": 2,
									    "borrowerNickname": "대여자",
									    "counterpartPhone": "01012345678",
									    "counterpartProfileImageUrl": "/local-images/profiles/1.jpg",
									    "startDate": "2026-11-20",
									    "endDate": "2026-11-22",
									    "tradeMethod": "DIRECT",
									    "rentalFee": 15000,
									    "deliveryFee": null,
									    "laundryBy": "BORROWER",
									    "laundryMethod": "DRY_CLEAN",
									    "rejectReason": null,
									    "rejectReasonDetail": null,
									    "cancelReason": null,
									    "canceledBy": null,
									    "requestedAt": "2026-11-18T10:00:00",
									    "expiresAt": "2026-11-20T10:00:00",
									    "acceptedAt": "2026-11-18T12:00:00",
									    "handedOverAt": "2026-11-20T10:00:00",
									    "receivedAt": "2026-11-20T11:00:00",
									    "returnedAt": "2026-11-22T18:00:00",
									    "completedAt": "2026-11-23T18:00:00",
									    "phoneHiddenAt": "2026-11-30T18:00:00"
									  }
									}
									"""),
							@ExampleObject(name = "CONTACT_HIDDEN", summary = "번호 숨김 기한에 도달한 완료 거래", value = """
									{
									  "success": true,
									  "timestamp": "2026-11-30 18:00:00",
									  "code": "SUCCESS_200",
									  "httpStatus": 200,
									  "message": "호출에 성공했습니다.",
									  "data": {
									    "rentalId": 1,
									    "status": "COMPLETED",
									    "nextAction": "NONE",
									    "nextActionBy": null,
									    "viewerRole": "BORROWER",
									    "clothingId": 10,
									    "clothingTitle": "하객룩 원피스",
									    "ownerId": 1,
									    "ownerNickname": "주인",
									    "borrowerId": 2,
									    "borrowerNickname": "대여자",
									    "counterpartPhone": null,
									    "counterpartProfileImageUrl": "/local-images/profiles/1.jpg",
									    "startDate": "2026-11-20",
									    "endDate": "2026-11-22",
									    "tradeMethod": "DIRECT",
									    "rentalFee": 15000,
									    "deliveryFee": null,
									    "laundryBy": "BORROWER",
									    "laundryMethod": "DRY_CLEAN",
									    "rejectReason": null,
									    "rejectReasonDetail": null,
									    "cancelReason": null,
									    "canceledBy": null,
									    "requestedAt": "2026-11-18T10:00:00",
									    "expiresAt": "2026-11-20T10:00:00",
									    "acceptedAt": "2026-11-18T12:00:00",
									    "handedOverAt": "2026-11-20T10:00:00",
									    "receivedAt": "2026-11-20T11:00:00",
									    "returnedAt": "2026-11-22T18:00:00",
									    "completedAt": "2026-11-23T18:00:00",
									    "phoneHiddenAt": "2026-11-30T18:00:00"
									  }
									}
									""")
					}))
	@GetMapping("/rentals/{rentalId}")
	public SuccessResponse<RentalDetailResponse> getDetail(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		return SuccessResponse.ok(rentalService.getDetail(userId, rentalId));
	}

	@Operation(summary = "전달 완료 처리 (TRD-510)", description = "옷 주인이 옷을 넘겼다고 표시한다. 수락 상태에서만 가능하고, 전달 직전 사진(HANDOVER)을 먼저 올려야 한다.")
	@PatchMapping("/rentals/{rentalId}/handover")
	public SuccessResponse<Void> handOver(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		rentalService.handOver(userId, rentalId);
		return SuccessResponse.ok();
	}

	@Operation(summary = "수령 확인 처리 (TRD-520)", description = "대여자가 옷을 받았다고 확인한다. 전달 상태에서만 가능하고, 수령 사진(RECEIVE)을 먼저 올려야 한다.")
	@PatchMapping("/rentals/{rentalId}/receipt")
	public SuccessResponse<Void> receive(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		rentalService.receive(userId, rentalId);
		return SuccessResponse.ok();
	}

	@Operation(summary = "반납 처리 (TRD-530)", description = "대여자가 옷을 돌려준다. 수령 상태에서만 가능하고, 반납 사진(RETURN)을 먼저 올려야 한다. 대여자가 세탁하는 거래는 세탁한 뒤 찍은 사진이 반납 사진이다.")
	@PatchMapping("/rentals/{rentalId}/return")
	public SuccessResponse<Void> returnItem(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		rentalService.returnItem(userId, rentalId);
		return SuccessResponse.ok();
	}

	@Operation(summary = "반납 확인·거래 완료 (TRD-540)",
			description = "옷 주인이 반납을 확인하고 거래를 끝낸다. 연락처는 완료 7일 뒤 숨겨진다.")
	@PatchMapping("/rentals/{rentalId}/complete")
	public SuccessResponse<Void> complete(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		rentalService.complete(userId, rentalId);
		return SuccessResponse.ok();
	}

	@Operation(summary = "체크포인트 사진 등록 (TRD-510, TRD-520, TRD-530)",
			description = "사진을 이미지 업로드 API로 먼저 올리고, 받은 id를 부위와 함께 보낸다. "
					+ "전면·후면·라벨 필수, 디테일 선택, 부위마다 한 장. "
					+ "HANDOVER=전달 직전(옷 주인, 수락 상태), RECEIVE=수령(대여자, 전달 상태), RETURN=반납(대여자, 수령 상태). "
					+ "같은 단계에 다시 올리면 기존 사진을 바꾼다. 사진을 올린 뒤 전달·수령·반납 API를 부른다.")
	@PostMapping("/rentals/{rentalId}/checkpoints/{stage}/photos")
	public SuccessResponse<Void> uploadCheckpointPhotos(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId,
			// RETURN_WASHED는 DB에만 있는 값이라 문서에서 뺀다(반납은 RETURN 한 번, 대여자 세탁이면 그 사진이 세탁 후 사진)
			@Parameter(description = "단계. HANDOVER=전달 직전, RECEIVE=수령, RETURN=반납", example = "HANDOVER",
					schema = @Schema(allowableValues = {"HANDOVER", "RECEIVE", "RETURN"}))
			@PathVariable RentalPhotoStage stage,
			@Valid @RequestBody CheckpointPhotoUploadRequest request) {
		checkpointService.uploadPhotos(userId, rentalId, stage, request.photos());
		return SuccessResponse.ok();
	}

	@Operation(summary = "체크포인트 사진 비교 조회 (TRD-550)",
			description = "등록 시·전달 직전·수령·반납 4단계 사진을 순서대로 준다. 거래 당사자만 볼 수 있다. "
					+ "등록 시는 옷 등록 사진이고, 아직 안 찍은 단계는 빈 목록이다.")
	@GetMapping("/rentals/{rentalId}/checkpoints")
	public SuccessResponse<RentalCheckpointResponse> getCheckpoints(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId) {
		return SuccessResponse.ok(checkpointService.getCheckpoints(userId, rentalId));
	}

	@Operation(summary = "대여 신청·거래 취소 (RENT-450)",
			description = "수락 전(REQUESTED)에는 신청자만 사유 없이 취소한다(본문 생략 가능). "
					+ "수락 후 전달 전(ACCEPTED)에는 옷 주인·대여자 모두 취소할 수 있고 사유가 필수다. "
					+ "옷을 넘긴 뒤(HANDED_OVER 이후)에는 취소할 수 없다. "
					+ "수락된 거래가 취소되면 그 기간은 다시 신청할 수 있게 된다.")
	@PatchMapping("/rentals/{rentalId}/cancel")
	public SuccessResponse<Void> cancel(
			@AuthenticationPrincipal Long userId,
			@PathVariable Long rentalId,
			// 수락 전 취소는 사유가 없으므로 본문 없이 들어오는 요청도 그대로 받는다.
			@Valid @RequestBody(required = false) RentalCancelRequest request) {
		rentalService.cancel(userId, rentalId, request == null ? null : request.reason());
		return SuccessResponse.ok();
	}

}
