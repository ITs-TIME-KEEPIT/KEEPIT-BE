package com.keepit.clothing.dto;

import java.util.List;

/**
 * 프로필 올린 옷 목록 한 묶음 (커서 방식, 홈 목록과 같은 규칙).
 * 다음 묶음은 nextCursor를 cursor 파라미터로 보내 받는다. 마지막 묶음이면 nextCursor는 null, hasNext는 false.
 * availableCount·unavailableCount는 탭별 전체 옷 개수이며(목록과 같은 탭 조건), 커서와 관계없이 매번 준다.
 */
public record UserClothingListResponse(
		List<UserClothingCardResponse> content,
		Long nextCursor,
		boolean hasNext,
		long availableCount,
		long unavailableCount
) {
}
