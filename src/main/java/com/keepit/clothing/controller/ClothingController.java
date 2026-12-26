package com.keepit.clothing.controller;

import com.keepit.clothing.dto.ClothingCountResponse;
import com.keepit.clothing.dto.ClothingCreateRequest;
import com.keepit.clothing.dto.ClothingDetailResponse;
import com.keepit.clothing.dto.ClothingIdResponse;
import com.keepit.clothing.dto.ClothingListResponse;
import com.keepit.clothing.dto.ClothingRentalStatusRequest;
import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.dto.ClothingUpdateRequest;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.service.ClothingManageService;
import com.keepit.clothing.service.ClothingQueryService;
import com.keepit.clothing.service.ClothingService;
import com.keepit.global.response.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 옷 등록·조회·관리 API (REG-320·330·340, BRW-201, BRW-210, MYP-610 / API 명세 13·14·18번).
 * 등록자는 액세스 토큰으로 인증된 회원이다(JWT 필터가 principal에 회원 id를 넣는다).
 * 응답의 시각은 모두 KST이고, 이미지는 URL로 준다(S3에서는 presigned 10분 유효).
 */
@Tag(name = "Clothing", description = "옷 등록·조회·관리")
@RestController
@RequestMapping("/api/v1/clothes")
@RequiredArgsConstructor
public class ClothingController {

	private final ClothingService clothingService;
	private final ClothingQueryService clothingQueryService;
	private final ClothingManageService clothingManageService;

	@Operation(summary = "옷 등록 (REG-320, REG-330, REG-340)",
			description = "먼저 이미지 업로드 API로 받은 imageId를 photos에 담아 보낸다. "
					+ "일반 사진은 전면·후면·라벨이 각각 1장 이상, 3장 이상이고 하자 사진을 합쳐 10장까지. "
					+ "하자 없음이면 하자 사진·설명은 무시한다. 잡화(ACC)는 사이즈 FREE·실측 없음으로 저장한다. "
					+ "세탁 방법을 보내지 않으면 DRY_CLEAN.")
	@PostMapping
	public ResponseEntity<SuccessResponse<ClothingIdResponse>> register(
			// 로그인한 회원 id. 인증이 없거나 프로필 미완료면 보안 필터에서 먼저 401·403으로 끝난다
			@AuthenticationPrincipal Long userId,
			@Valid @RequestBody ClothingCreateRequest request) {
		// 등록자를 토큰의 회원으로 저장한다(본인이 올린 이미지만 연결된다)
		Long clothesId = clothingService.register(userId, request);
		SuccessResponse<ClothingIdResponse> body = SuccessResponse.created(new ClothingIdResponse(clothesId));
		return ResponseEntity.status(body.getHttpStatus()).body(body);
	}

	@Operation(summary = "옷 목록 (BRW-201, BRW-202, BRW-203, BRW-204)",
			description = "대여 가능한 옷 중 필터·검색에 맞는 옷을 최신 등록순으로 size개씩 준다(대여 중지·삭제 제외, 무한 스크롤). "
					+ "처음에는 cursor 없이 호출하고, 다음 묶음은 응답의 nextCursor를 cursor로 보낸다(필터는 처음과 같게). "
					+ "필터는 모두 선택이고, 같은 필터 안은 OR, 필터끼리는 AND. 다중 값은 sizes=S&sizes=M처럼 반복해서 보낸다. "
					+ "날짜(startDate·endDate)를 주면 그 기간과 하루라도 겹치는 대여 불가 기간·진행 중 거래가 있는 옷을 뺀다. "
					+ "택배 버퍼·예약 간격은 보지 않아, 예약 바로 앞뒤 날짜는 목록에 보여도 신청 때 막힐 수 있다. "
					+ "결과 개수는 같은 필터로 GET /api/v1/clothes/count를 부른다. "
					+ "minFee > maxFee, 검색어 30자 초과, 날짜 한쪽만·시작일 > 종료일·7일 초과·시작일이 오늘 이전, "
					+ "형식·범위 오류는 GLOBAL_400_3.")
	@GetMapping
	public SuccessResponse<ClothingListResponse> getList(
			@Parameter(description = "카테고리 (없으면 전체)")
			@RequestParam(required = false) ClothingCategory category,
			@Parameter(description = "지역 id (없으면 모든 지역, 없는 id면 빈 결과)")
			@RequestParam(required = false)
			@Min(value = 1, message = "지역 값이 올바르지 않습니다.") Integer regionId,
			@Parameter(description = "사이즈 (여러 개 가능, 정확 일치). 사이즈를 고르면 잡화(ACC)는 빠진다")
			@RequestParam(required = false) List<ClothingSize> sizes,
			@Parameter(description = "컬러 (여러 개 가능, 고른 색 중 하나라도 있는 옷)")
			@RequestParam(required = false) List<Color> colors,
			@Parameter(description = "최소 대여료 (원, 포함)")
			@RequestParam(required = false)
			@Min(value = 0, message = "가격 값이 올바르지 않습니다.") Integer minFee,
			@Parameter(description = "최대 대여료 (원, 포함)")
			@RequestParam(required = false)
			@Min(value = 0, message = "가격 값이 올바르지 않습니다.") Integer maxFee,
			@Parameter(description = "제목 검색어 (포함 검색, 앞뒤 공백 제외 30자까지, 비우면 조건 없음)")
			@RequestParam(required = false) String keyword,
			@Parameter(description = "대여 희망 시작일 yyyy-MM-dd (endDate와 함께, 오늘 이후)")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
			@Parameter(description = "대여 희망 종료일 yyyy-MM-dd (startDate와 함께, 양 끝 포함 최대 7일)")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
			// 커서는 1 이상의 옷 id만 받는다. 범위 밖·형식 오류는 공통 처리에서 GLOBAL_400_3
			@Parameter(description = "앞 응답의 nextCursor (마지막으로 받은 clothesId, 없으면 처음부터)")
			@RequestParam(required = false)
			@Min(value = 1, message = "커서 값이 올바르지 않습니다.") Long cursor,
			@Parameter(description = "한 번에 받을 개수 (기본 20, 최대 50)")
			@RequestParam(defaultValue = "" + ClothingQueryService.DEFAULT_PAGE_SIZE)
			@Min(value = 1, message = "페이지 크기가 올바르지 않습니다.")
			@Max(value = ClothingQueryService.MAX_PAGE_SIZE, message = "페이지 크기가 올바르지 않습니다.") int size) {
		// 필터를 조건 하나로 모은다(정리·가격 범위·검색어 길이 확인은 조건에서)
		ClothingSearchCondition condition = new ClothingSearchCondition(category, regionId, sizes, colors, minFee,
				maxFee, keyword, startDate, endDate);
		return SuccessResponse.ok(clothingQueryService.getList(condition, cursor, size));
	}

	@Operation(summary = "옷 목록 결과 개수 (BRW-202, BRW-203, BRW-204)",
			description = "목록과 같은 필터로 센 옷 개수(필터 시트 \"N개 옷 보기\", 검색 결과 개수). 파라미터는 목록에서 cursor·size만 뺀 것이고 "
					+ "규칙도 같다. 오류는 GLOBAL_400_3.")
	@GetMapping("/count")
	public SuccessResponse<ClothingCountResponse> getCount(
			@Parameter(description = "카테고리 (없으면 전체)")
			@RequestParam(required = false) ClothingCategory category,
			@Parameter(description = "지역 id (없으면 모든 지역, 없는 id면 0)")
			@RequestParam(required = false)
			@Min(value = 1, message = "지역 값이 올바르지 않습니다.") Integer regionId,
			@Parameter(description = "사이즈 (여러 개 가능, 정확 일치). 사이즈를 고르면 잡화(ACC)는 빠진다")
			@RequestParam(required = false) List<ClothingSize> sizes,
			@Parameter(description = "컬러 (여러 개 가능, 고른 색 중 하나라도 있는 옷)")
			@RequestParam(required = false) List<Color> colors,
			@Parameter(description = "최소 대여료 (원, 포함)")
			@RequestParam(required = false)
			@Min(value = 0, message = "가격 값이 올바르지 않습니다.") Integer minFee,
			@Parameter(description = "최대 대여료 (원, 포함)")
			@RequestParam(required = false)
			@Min(value = 0, message = "가격 값이 올바르지 않습니다.") Integer maxFee,
			@Parameter(description = "제목 검색어 (포함 검색, 앞뒤 공백 제외 30자까지, 비우면 조건 없음)")
			@RequestParam(required = false) String keyword,
			@Parameter(description = "대여 희망 시작일 yyyy-MM-dd (endDate와 함께, 오늘 이후)")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
			@Parameter(description = "대여 희망 종료일 yyyy-MM-dd (startDate와 함께, 양 끝 포함 최대 7일)")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
		// 목록과 같은 조건 객체로 센다
		ClothingSearchCondition condition = new ClothingSearchCondition(category, regionId, sizes, colors, minFee,
				maxFee, keyword, startDate, endDate);
		return SuccessResponse.ok(clothingQueryService.count(condition));
	}

	@Operation(summary = "옷 상세 (BRW-210)",
			description = "대여 중지 옷도 status와 함께 준다. 없거나 삭제된 옷은 CLOTHING_404_1. "
					+ "대여 불가 기간은 등록자가 막아 둔 원본 구간이고, 대여 가능 날짜 계산은 대여 일정 API를 쓴다.")
	@GetMapping("/{clothesId}")
	public SuccessResponse<ClothingDetailResponse> getDetail(@PathVariable Long clothesId) {
		return SuccessResponse.ok(clothingQueryService.getDetail(clothesId));
	}

	@Operation(summary = "옷 수정 (MYP-610, REG-320)",
			description = "등록자 본인만 수정할 수 있다(아니면 CLOTHING_403_1). 없거나 삭제된 옷은 CLOTHING_404_1. "
					+ "사진을 뺀 등록 필드는 전체 교체하고 규칙은 등록과 같다. 진행 중 거래가 있어도 수정할 수 있다. "
					+ "하자 여부(hasDefect)는 받지 않는다(바꿀 수 없음). 하자 설명은 하자 있음인 옷만 저장한다. "
					+ "photos에는 설명을 바꿀 사진만 보낸다(photoId는 상세의 photos[].photoId, 빈 값이면 설명 삭제). "
					+ "보내지 않은 사진의 설명은 그대로다. 종료일이 오늘 이전인 대여 불가 기간은 서버가 빼고 저장한다. "
					+ "지역은 바꿀 때만 열린 지역인지 확인한다.")
	@PutMapping("/{clothesId}")
	public SuccessResponse<ClothingIdResponse> update(
			// 로그인한 회원 id. 인증이 없거나 프로필 미완료면 보안 필터에서 먼저 401·403으로 끝난다
			@AuthenticationPrincipal Long userId,
			@PathVariable Long clothesId,
			@Valid @RequestBody ClothingUpdateRequest request) {
		// 본인 옷인지 확인한 뒤 등록과 같은 규칙으로 검증해 바꾸고, 옷 id를 준다(화면은 상세를 다시 조회)
		return SuccessResponse.ok(clothingManageService.update(userId, clothesId, request));
	}

	@Operation(summary = "옷 대여 중지·재개 (MYP-610)",
			description = "등록자 본인만 바꿀 수 있다(아니면 CLOTHING_403_1). 없거나 삭제된 옷은 CLOTHING_404_1. "
					+ "PAUSED면 홈 목록에서 빠지고 새 대여 신청을 받지 않으며, 상세는 계속 조회된다. "
					+ "이미 수락된 거래는 그대로 진행된다. 이미 같은 상태여도 성공으로 처리한다.")
	@PatchMapping("/{clothesId}/rental-status")
	public SuccessResponse<ClothingRentalStatusResponse> changeRentalStatus(
			// 로그인한 회원 id. 인증이 없거나 프로필 미완료면 보안 필터에서 먼저 401·403으로 끝난다
			@AuthenticationPrincipal Long userId,
			@PathVariable Long clothesId,
			@Valid @RequestBody ClothingRentalStatusRequest request) {
		// 본인 옷인지 확인한 뒤 상태를 바꾸고, 바뀐(또는 그대로인) 현재 상태를 준다
		return SuccessResponse.ok(clothingManageService.changeRentalStatus(userId, clothesId, request.status()));
	}

	@Operation(summary = "옷 삭제 (MYP-610)",
			description = "등록자 본인만 삭제할 수 있다(아니면 CLOTHING_403_1). 없거나 이미 삭제된 옷은 CLOTHING_404_1. "
					+ "수락 이후 반납 확인 전인 거래가 있으면 CLOTHING_409_1. "
					+ "삭제하면 목록·상세에서 빠지고 새 대여 신청을 받지 않는다. "
					+ "신청을 한 번이라도 받은 옷은 거래 내역·체크포인트의 옷 정보와 사진이 계속 보인다. "
					+ "신청을 받은 적이 없는 옷은 등록 사진도 함께 지운다.")
	@DeleteMapping("/{clothesId}")
	public SuccessResponse<Void> delete(
			// 로그인한 회원 id. 인증이 없거나 프로필 미완료면 보안 필터에서 먼저 401·403으로 끝난다
			@AuthenticationPrincipal Long userId,
			@PathVariable Long clothesId) {
		// 본인 옷·진행 중 거래를 확인한 뒤 삭제 시각을 기록하고, 거래 이력이 없으면 사진도 정리한다. 응답 data는 없다
		clothingManageService.delete(userId, clothesId);
		return SuccessResponse.ok();
	}

}
