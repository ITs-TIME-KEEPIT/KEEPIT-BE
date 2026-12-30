package com.keepit.rental.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 내 거래 내역 응답 (MYP-601). 탭 이름을 키로 묶음을 담는다.
 *
 * <p>화면에 처음 들어올 때는 role 없이 불러 두 탭을 한 번에 받고, 한 탭에서 스크롤을 내릴 때는
 * 그 탭의 role과 cursor만 보낸다. 그래서 요청하지 않은 탭은 응답에서 빠진다(키 자체가 없다).
 * 탭마다 스크롤 위치가 달라 nextCursor·hasNext도 탭별로 따로 내려준다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "탭 이름을 키로 묶은 내 거래 내역. 요청한 탭만 들어간다.")
public record MyRentalTabsResponse(
		@JsonProperty("BORROWER")
		@Schema(description = "빌린 옷 탭. 이 탭을 요청하지 않았으면 키가 없다.", nullable = true)
		MyRentalListResponse borrowed,
		@JsonProperty("OWNER")
		@Schema(description = "빌려준 옷 탭. 이 탭을 요청하지 않았으면 키가 없다.", nullable = true)
		MyRentalListResponse lent
) {

	/** 한 탭만 요청했을 때. 나머지 키는 응답에서 빠진다. */
	public static MyRentalTabsResponse of(MyRentalRole role, MyRentalListResponse page) {
		return role == MyRentalRole.BORROWER
				? new MyRentalTabsResponse(page, null)
				: new MyRentalTabsResponse(null, page);
	}

}
