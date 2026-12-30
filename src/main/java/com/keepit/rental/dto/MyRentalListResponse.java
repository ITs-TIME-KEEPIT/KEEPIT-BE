package com.keepit.rental.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 내 거래 내역 한 탭의 한 묶음 (MYP-601, 커서 방식 무한 스크롤).
 * 다음 묶음은 nextCursor를 cursor 파라미터로, 그 탭의 role과 함께 보내 받는다.
 * 마지막 묶음이면 nextCursor는 null, hasNext는 false다. 전체 개수는 세지 않는다.
 */
@Schema(description = "내 거래 내역 한 탭의 한 묶음")
public record MyRentalListResponse(
		@Schema(description = "거래 카드 목록. 거래가 없으면 빈 배열이다.")
		List<MyRentalResponse> content,
		@Schema(description = "다음 묶음의 cursor에 넣을 마지막 거래 id. 마지막 묶음이면 null이다.",
				example = "123", nullable = true)
		Long nextCursor,
		@Schema(description = "true면 다음 묶음이 있고, false면 마지막 묶음이다.", example = "true")
		boolean hasNext
) {

}
