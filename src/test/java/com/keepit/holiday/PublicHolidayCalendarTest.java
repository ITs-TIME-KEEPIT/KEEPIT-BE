package com.keepit.holiday;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.SortedMap;
import org.junit.jupiter.api.Test;

/**
 * 공휴일 표가 실제 달력과 맞는지 확인한다.
 * 날짜는 한국천문연구원 특일정보를 받아 만든 공개 자료로 맞춰 두었다.
 */
class PublicHolidayCalendarTest {

	private final PublicHolidayCalendar calendar = new PublicHolidayCalendar();

	@Test
	void 설날은_사흘_연휴다() {
		SortedMap<LocalDate, String> found = calendar.between(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 28));

		// 2027년 설날은 2/6(토)~2/8(월), 토·일과 겹쳐 2/9(화)가 대체공휴일이다
		assertThat(found.keySet()).containsExactly(
				LocalDate.of(2027, 2, 6), LocalDate.of(2027, 2, 7),
				LocalDate.of(2027, 2, 8), LocalDate.of(2027, 2, 9));
		assertThat(found.get(LocalDate.of(2027, 2, 9))).isEqualTo("대체공휴일(설날)");
	}

	@Test
	void 주말과_겹치면_대체공휴일이_따라붙는다() {
		// 2026년 광복절은 토요일이라 다음 월요일이 대체공휴일이다
		assertThat(calendar.isHoliday(LocalDate.of(2026, 8, 15))).isTrue();
		assertThat(calendar.between(LocalDate.of(2026, 8, 15), LocalDate.of(2026, 8, 17)))
				.containsEntry(LocalDate.of(2026, 8, 17), "대체공휴일(광복절)");
	}

	@Test
	void 근로자의_날은_공휴일이_아니다() {
		// 유급휴일이지 관공서 공휴일이 아니라서 달력에 빨간 날로 칠하지 않는다
		assertThat(calendar.isHoliday(LocalDate.of(2026, 5, 1))).isFalse();
		assertThat(calendar.isHoliday(LocalDate.of(2027, 5, 1))).isFalse();
	}

	@Test
	void 구간_밖의_공휴일은_주지_않는다() {
		// 성탄절 하루 전까지만 물어보면 성탄절은 빠진다
		assertThat(calendar.between(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 24))).isEmpty();
		assertThat(calendar.between(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 25)))
				.containsEntry(LocalDate.of(2026, 12, 25), "성탄절");
	}

	@Test
	void 표에_없는_해는_공휴일이_없다() {
		// 해가 바뀌면 표를 채워야 한다는 걸 드러내 둔다
		assertThat(calendar.between(LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31))).isEmpty();
	}

	@Test
	void 구간이_뒤집혀_있으면_빈_값이다() {
		assertThat(calendar.between(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 1, 1))).isEmpty();
	}

}
