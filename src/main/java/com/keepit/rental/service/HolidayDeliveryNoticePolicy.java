package com.keepit.rental.service;

import com.keepit.holiday.entity.Holiday;
import com.keepit.holiday.repository.HolidayRepository;
import com.keepit.rental.dto.HolidayDeliveryNotice;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 연휴 택배 안내를 띄울지 정한다 (RENT-410).
 *
 * <p>띄우는 조건은 화면 메모를 그대로 옮긴 것이다. 거래 방식이 택배이고, 대여 기간(배송 기간 포함)이
 * <b>연휴 시작 14일 전부터 연휴 마지막 날 사이</b>에 걸치면 안내한다. 연휴 전에는 택배사 접수가 몰려
 * 마감이 앞당겨지고, 연휴 중에는 배송이 밀리기 때문이다.
 *
 * <p>안내일 뿐이라 신청을 막지 않는다. 같은 신청에서 한 번만 보여주는 건 화면 몫이라, 조건에 맞으면 계속 내려준다.
 */
@Component
@RequiredArgsConstructor
public class HolidayDeliveryNoticePolicy {

	/** 연휴 시작 며칠 전부터 안내할지. */
	static final int NOTICE_LEAD_DAYS = 14;

	private final HolidayRepository holidayRepository;

	/** 안내할 연휴가 있으면 준다. 직거래이거나 걸리는 연휴가 없으면 비어 있다. */
	public Optional<HolidayDeliveryNotice> noticeFor(RentalPeriod period, TradeMethod tradeMethod) {
		if (period == null || tradeMethod != TradeMethod.DELIVERY) {
			return Optional.empty();
		}

		// 택배는 대여 기간 앞뒤로 배송 기간이 붙으므로, 실제로 택배가 오가는 구간으로 따진다
		RentalPeriod shipping = period.expand(RentalSchedulePolicy.DELIVERY_BUFFER_DAYS);

		// 연휴 시작 14일 전까지 당겨서 겹치는지 보려면, 찾을 때 그만큼 뒤로 넓혀 준다
		List<Holiday> found = holidayRepository
				.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(
						shipping.endDate().plusDays(NOTICE_LEAD_DAYS), shipping.startDate());

		// 여러 연휴에 걸치면 가장 먼저 오는 것을 안내한다
		return found.stream().findFirst().map(holiday -> toNotice(holiday, period));
	}

	private HolidayDeliveryNotice toNotice(Holiday holiday, RentalPeriod period) {
		return new HolidayDeliveryNotice(
				holiday.getName(),
				holiday.getStartDate(),
				holiday.getEndDate(),
				holiday.getDeliveryCutoffDate(),
				// 받는 날에 맞춰 도착하려면 배송 기간만큼 앞서 보내야 한다
				period.startDate().minusDays(RentalSchedulePolicy.DELIVERY_BUFFER_DAYS));
	}

}
