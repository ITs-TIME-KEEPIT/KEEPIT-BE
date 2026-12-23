package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.holiday.entity.Holiday;
import com.keepit.holiday.repository.HolidayRepository;
import com.keepit.rental.dto.HolidayDeliveryNotice;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 연휴 택배 안내를 띄울지 고르는 규칙을 확인한다 (RENT-410).
 * 2027년 설날 연휴(2/6~2/9)를 기준으로 본다.
 */
@ExtendWith(MockitoExtension.class)
class HolidayDeliveryNoticePolicyTest {

	private static final LocalDate 연휴_시작 = LocalDate.of(2027, 2, 6);
	private static final LocalDate 연휴_끝 = LocalDate.of(2027, 2, 9);

	@Mock
	private HolidayRepository holidayRepository;

	private HolidayDeliveryNoticePolicy policy;

	@BeforeEach
	void setUp() {
		policy = new HolidayDeliveryNoticePolicy(holidayRepository);
	}

	@Test
	void 택배가_연휴에_걸리면_안내한다() {
		givenHoliday();

		Optional<HolidayDeliveryNotice> notice = policy.noticeFor(
				new RentalPeriod(LocalDate.of(2027, 2, 7), LocalDate.of(2027, 2, 9)), TradeMethod.DELIVERY);

		assertThat(notice).isPresent();
		assertThat(notice.get().name()).isEqualTo("설날 연휴");
		assertThat(notice.get().startDate()).isEqualTo(연휴_시작);
		assertThat(notice.get().endDate()).isEqualTo(연휴_끝);
	}

	@Test
	void 직거래면_안내하지_않는다() {
		Optional<HolidayDeliveryNotice> notice = policy.noticeFor(
				new RentalPeriod(LocalDate.of(2027, 2, 7), LocalDate.of(2027, 2, 9)), TradeMethod.DIRECT);

		// 택배가 아니면 연휴를 찾아볼 필요도 없다
		assertThat(notice).isEmpty();
		verify(holidayRepository, never())
				.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any());
	}

	@Test
	void 걸리는_연휴가_없으면_안내하지_않는다() {
		when(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any()))
				.thenReturn(List.of());

		assertThat(policy.noticeFor(new RentalPeriod(LocalDate.of(2027, 5, 1), LocalDate.of(2027, 5, 3)),
				TradeMethod.DELIVERY)).isEmpty();
	}

	@Test
	void 연휴_시작_14일_전까지_당겨서_찾는다() {
		givenHoliday();

		policy.noticeFor(new RentalPeriod(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 22)),
				TradeMethod.DELIVERY);

		// 배송 기간 2일을 붙인 뒤 다시 14일을 더해 찾는다: 1/22 + 2 + 14 = 2/7
		ArgumentCaptor<LocalDate> to = ArgumentCaptor.forClass(LocalDate.class);
		ArgumentCaptor<LocalDate> from = ArgumentCaptor.forClass(LocalDate.class);
		verify(holidayRepository)
				.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(to.capture(), from.capture());
		assertThat(to.getValue()).isEqualTo(LocalDate.of(2027, 2, 7));
		assertThat(from.getValue()).isEqualTo(LocalDate.of(2027, 1, 18));
	}

	@Test
	void 예상_도착일은_받는_날에서_배송_기간만큼_당긴_날이다() {
		// 2/3에 받으려면 2/1부터 배송이 시작돼야 하고, 그 구간이 연휴 안내 구간(1/23~2/9)에 걸린다.
		// 연휴가 끝난 뒤 날짜로 재면 실제로는 안내가 뜨지 않아 계산을 확인하는 뜻이 없어진다
		givenHoliday();

		Optional<HolidayDeliveryNotice> notice = policy.noticeFor(
				new RentalPeriod(LocalDate.of(2027, 2, 3), LocalDate.of(2027, 2, 5)), TradeMethod.DELIVERY);

		assertThat(notice).isPresent();
		assertThat(notice.get().expectedArrivalDate()).isEqualTo(LocalDate.of(2027, 2, 1));
	}

	@Test
	void 택배_접수_마감일은_아직_비어_있을_수_있다() {
		// 택배사 공지가 나오기 전에는 마감일을 모른다. 화면은 그 줄만 숨긴다
		givenHoliday();

		Optional<HolidayDeliveryNotice> notice = policy.noticeFor(
				new RentalPeriod(LocalDate.of(2027, 2, 7), LocalDate.of(2027, 2, 9)), TradeMethod.DELIVERY);

		assertThat(notice).isPresent();
		assertThat(notice.get().deliveryCutoffDate()).isNull();
	}

	@Test
	void 여러_연휴에_걸리면_가장_먼저_오는_연휴를_안내한다() {
		Holiday 설날 = holiday("설날 연휴", 연휴_시작, 연휴_끝);
		Holiday 삼일절 = holiday("삼일절", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 1));
		when(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any()))
				.thenReturn(List.of(설날, 삼일절));

		Optional<HolidayDeliveryNotice> notice = policy.noticeFor(
				new RentalPeriod(LocalDate.of(2027, 2, 7), LocalDate.of(2027, 2, 9)), TradeMethod.DELIVERY);

		assertThat(notice).isPresent();
		assertThat(notice.get().name()).isEqualTo("설날 연휴");
	}

	private void givenHoliday() {
		when(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any()))
				.thenReturn(List.of(holiday("설날 연휴", 연휴_시작, 연휴_끝)));
	}

	private static Holiday holiday(String name, LocalDate start, LocalDate end) {
		return Holiday.builder().name(name).startDate(start).endDate(end).build();
	}

}
