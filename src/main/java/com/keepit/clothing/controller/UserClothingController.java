package com.keepit.clothing.controller;

import com.keepit.clothing.dto.UserClothingListResponse;
import com.keepit.clothing.dto.UserClothingTab;
import com.keepit.clothing.service.ClothingQueryService;
import com.keepit.clothing.service.UserClothingQueryService;
import com.keepit.global.response.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 프로필의 올린 옷 조회 API (BRW-220 / API 명세 16번). 프로필 정보(API 15번)는 회원 파트 담당이다.
 * 로그인한 회원만 부를 수 있다(보안 필터). 조회하는 사람과 관계없이 같은 결과를 준다.
 */
@Tag(name = "Clothing", description = "옷 등록·조회·관리")
@RestController
@RequestMapping("/api/v1/users/{userId}/clothes")
@RequiredArgsConstructor
public class UserClothingController {

	private final UserClothingQueryService userClothingQueryService;

	@Operation(summary = "프로필 올린 옷 목록 (BRW-220)",
			description = "그 회원이 올린 옷(삭제 제외)을 탭별로 최신 등록순 size개씩 주고, 탭별 개수를 함께 준다. "
					+ "tab은 옷 상태와 다른 값이다: AVAILABLE(대여 가능) = 상태 AVAILABLE이고 진행 중 거래 없음, "
					+ "UNAVAILABLE(대여 중지·거래 중) = 상태 PAUSED이거나 진행 중 거래 있음 "
					+ "(거래 중인 옷은 상태가 AVAILABLE이어도 UNAVAILABLE 탭). "
					+ "회원 확인은 하지 않아 없는 회원이면 빈 목록과 개수 0이다. size는 1~50.")
	@GetMapping
	public SuccessResponse<UserClothingListResponse> getUserList(
			// 숫자가 아닌 userId는 공통 처리에서 GLOBAL_400_3
			@Parameter(description = "옷을 올린 회원 id") @PathVariable Long userId,
			// 탭은 AVAILABLE·UNAVAILABLE만 받는다. 없으면 대여 가능 탭, 잘못된 값은 GLOBAL_400_3
			@Parameter(description = "탭 AVAILABLE(대여 가능)·UNAVAILABLE(대여 중지·거래 중), 옷 상태와 다른 값 (기본 AVAILABLE)")
			@RequestParam(defaultValue = "AVAILABLE") UserClothingTab tab,
			// 커서는 1 이상의 옷 id만 받는다. 범위 밖·형식 오류는 공통 처리에서 GLOBAL_400_3
			@Parameter(description = "앞 응답의 nextCursor (마지막으로 받은 clothesId, 없으면 처음부터)")
			@RequestParam(required = false)
			@Min(value = 1, message = "커서 값이 올바르지 않습니다.") Long cursor,
			@Parameter(description = "한 번에 받을 개수 (기본 20, 최대 50)")
			@RequestParam(defaultValue = "" + ClothingQueryService.DEFAULT_PAGE_SIZE)
			@Min(value = 1, message = "페이지 크기가 올바르지 않습니다.")
			@Max(value = ClothingQueryService.MAX_PAGE_SIZE, message = "페이지 크기가 올바르지 않습니다.") int size) {
		// 경로의 회원 옷만 조회한다. 조회하는 사람(토큰의 회원)은 결과에 영향을 주지 않는다
		return SuccessResponse.ok(userClothingQueryService.getUserList(userId, tab, cursor, size));
	}

}
