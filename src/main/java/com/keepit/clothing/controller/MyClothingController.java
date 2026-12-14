package com.keepit.clothing.controller;

import com.keepit.clothing.dto.MyClothingListResponse;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.service.ClothingQueryService;
import com.keepit.clothing.service.MyClothingQueryService;
import com.keepit.global.response.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내가 올린 옷 조회 API (MYP-610). 로그인 회원 본인의 옷만 다룬다.
 * 수정 화면은 별도 API 없이 옷 상세(GET /api/v1/clothes/{clothesId})를 쓴다(12/06 결정).
 */
@Tag(name = "Clothing", description = "옷 등록·조회·관리")
@RestController
@RequestMapping("/api/v1/users/me/clothes")
@RequiredArgsConstructor
public class MyClothingController {

	private final MyClothingQueryService myClothingQueryService;

	@Operation(summary = "내 옷 목록 (MYP-610)",
			description = "내가 올린 옷(대여 가능·대여 중지, 삭제 제외)을 최신 등록순으로 size개씩 준다(무한 스크롤). "
					+ "처음에는 cursor 없이 호출하고, 다음 묶음은 응답의 nextCursor를 cursor로 보낸다. size는 1~50. "
					+ "배지는 서버가 정하지 않는다: receivedRequestCount·pendingResponseDeadline은 지금 수락할 수 있는 "
					+ "대기 신청만 세고, inProgressRentals는 수락 이후 반납 확인 전 거래 전부(시작일 순, 없으면 []), "
					+ "lastCompletedAt은 가장 최근 완료(반납 확인) 시각이다.")
	@GetMapping
	public SuccessResponse<MyClothingListResponse> getMyList(
			// 로그인한 회원 id. 인증이 없거나 프로필 미완료면 보안 필터에서 먼저 401·403으로 끝난다
			@AuthenticationPrincipal Long userId,
			// 상태 필터. 없으면 대여 가능·대여 중지 모두, 잘못된 값은 공통 처리에서 GLOBAL_400_3
			@Parameter(description = "대여 상태 필터 AVAILABLE·PAUSED (없으면 둘 다)")
			@RequestParam(required = false) ClothingStatus status,
			// 커서는 1 이상의 옷 id만 받는다. 범위 밖·형식 오류는 공통 처리에서 GLOBAL_400_3
			@Parameter(description = "앞 응답의 nextCursor (마지막으로 받은 clothesId, 없으면 처음부터)")
			@RequestParam(required = false)
			@Min(value = 1, message = "커서 값이 올바르지 않습니다.") Long cursor,
			@Parameter(description = "한 번에 받을 개수 (기본 20, 최대 50)")
			@RequestParam(defaultValue = "" + ClothingQueryService.DEFAULT_PAGE_SIZE)
			@Min(value = 1, message = "페이지 크기가 올바르지 않습니다.")
			@Max(value = ClothingQueryService.MAX_PAGE_SIZE, message = "페이지 크기가 올바르지 않습니다.") int size) {
		// 토큰의 회원 id로만 조회하므로 남의 옷은 나오지 않는다
		return SuccessResponse.ok(myClothingQueryService.getMyList(userId, status, cursor, size));
	}

}
