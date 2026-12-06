package com.keepit.clothing.dto;

import java.util.List;

/**
 * 내 옷 목록 한 묶음 (커서 방식, 홈 목록과 같은 규칙).
 * 다음 묶음은 nextCursor를 cursor 파라미터로 보내 받는다. 마지막 묶음이면 nextCursor는 null, hasNext는 false.
 */
public record MyClothingListResponse(
		List<MyClothingCardResponse> content,
		Long nextCursor,
		boolean hasNext
) {
}
