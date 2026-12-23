package com.keepit.rental.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

/**
 * 연휴 택배 안내 (RENT-410). 택배로 신청할 때 대여 기간이 연휴에 걸리면 비용 확인 응답에 함께 내려간다.
 * 안내일 뿐이라 신청을 막지는 않는다. 화면은 "확인했어요 / 직거래로 바꿀게요"를 묻고, 같은 신청에서 한 번만 띄운다.
 */
@Schema(name = "HolidayDeliveryNotice", description = "연휴 택배 안내. 해당 없으면 null")
public record HolidayDeliveryNotice(
		@Schema(description = "연휴 이름", example = "설날 연휴")
		String name,
		@Schema(description = "연휴 시작일", example = "2027-02-06")
		LocalDate startDate,
		@Schema(description = "연휴 마지막 날", example = "2027-02-08")
		LocalDate endDate,
		@Schema(description = "택배 접수 마감일. 택배사 공지가 나오기 전이면 null", example = "2027-02-04")
		LocalDate deliveryCutoffDate,
		@Schema(description = "옷이 도착할 것으로 보는 날. 받는 날에서 배송 기간만큼 당긴 날이다", example = "2027-02-10")
		LocalDate expectedArrivalDate
) {
}
