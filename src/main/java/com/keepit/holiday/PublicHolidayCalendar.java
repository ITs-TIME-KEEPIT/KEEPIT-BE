package com.keepit.holiday;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * 관공서 공휴일 표. 달력에 빨간 날을 표시하는 데 쓴다 (RENT-410).
 *
 * <p>공휴일을 계산해 주는 자바 라이브러리를 쓰려 했지만(11/4 회의 결정) 한국을 지원하는 것이 없다.
 * 가장 널리 쓰이는 Jollyday에도 한국이 빠져 있고, 설·추석이 음력이라 날짜를 직접 계산해야 한다.
 * 그래서 2026~2027년 공휴일을 여기에 적어 둔다. 날짜는 관보에 실리는 월력요항을 정리한 공개 자료
 * (<a href="https://github.com/hyunbinseo/holidays-kr">holidays-kr</a>)와 한국천문연구원 특일정보 기반 자료,
 * 두 곳이 일치하는 것으로 확인했다. 해를 더할 때도 이 자료에서 날짜를 가져오면 된다.
 *
 * <p>주의할 점:
 * <ul>
 *   <li>근로자의 날(5/1)은 뺐다. 유급휴일이지 관공서 공휴일이 아니라서 달력에 빨간 날로 칠하지 않는다.</li>
 *   <li>임시공휴일은 그때그때 정해지므로 여기에 없다. 생기면 이 표에 더하고 배포해야 한다.</li>
 *   <li>해가 바뀌면 그다음 해를 더해야 한다. 표에 없는 해는 공휴일이 없는 것으로 나온다.</li>
 * </ul>
 *
 * <p>나중에 특일정보 API를 직접 부르게 되면 이 클래스만 갈아끼우면 된다.
 */
@Component
public class PublicHolidayCalendar {

	private static final Map<LocalDate, String> HOLIDAYS = holidays();

	/** 조회 구간 [from, to] 안의 공휴일을 날짜 순으로 준다. 구간이 뒤집혀 있으면 빈 값이다. */
	public SortedMap<LocalDate, String> between(LocalDate from, LocalDate to) {
		TreeMap<LocalDate, String> found = new TreeMap<>();
		if (from == null || to == null || from.isAfter(to)) {
			return Collections.unmodifiableSortedMap(found);
		}
		// 구간이 길어야 두어 달이라 하루씩 훑어도 충분하다
		for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
			String name = HOLIDAYS.get(day);
			if (name != null) {
				found.put(day, name);
			}
		}
		return Collections.unmodifiableSortedMap(found);
	}

	/** 그날이 공휴일인지. */
	public boolean isHoliday(LocalDate date) {
		return date != null && HOLIDAYS.containsKey(date);
	}

	private static Map<LocalDate, String> holidays() {
		Map<LocalDate, String> days = new LinkedHashMap<>();

		// 2026년
		put(days, "2026-01-01", "신정");
		put(days, "2026-02-16", "설날");
		put(days, "2026-02-17", "설날");
		put(days, "2026-02-18", "설날");
		put(days, "2026-03-01", "삼일절");
		put(days, "2026-03-02", "대체공휴일(삼일절)");
		put(days, "2026-05-05", "어린이날");
		put(days, "2026-05-24", "부처님오신날");
		put(days, "2026-05-25", "대체공휴일(부처님오신날)");
		put(days, "2026-06-03", "전국동시지방선거");
		put(days, "2026-06-06", "현충일");
		put(days, "2026-07-17", "제헌절");
		put(days, "2026-08-15", "광복절");
		put(days, "2026-08-17", "대체공휴일(광복절)");
		put(days, "2026-09-24", "추석");
		put(days, "2026-09-25", "추석");
		put(days, "2026-09-26", "추석");
		put(days, "2026-10-03", "개천절");
		put(days, "2026-10-05", "대체공휴일(개천절)");
		put(days, "2026-10-09", "한글날");
		put(days, "2026-12-25", "성탄절");

		// 2027년
		put(days, "2027-01-01", "신정");
		put(days, "2027-02-06", "설날");
		put(days, "2027-02-07", "설날");
		put(days, "2027-02-08", "설날");
		put(days, "2027-02-09", "대체공휴일(설날)");
		put(days, "2027-03-01", "삼일절");
		put(days, "2027-05-05", "어린이날");
		put(days, "2027-05-13", "부처님오신날");
		put(days, "2027-06-06", "현충일");
		put(days, "2027-07-17", "제헌절");
		put(days, "2027-07-19", "대체공휴일(제헌절)");
		put(days, "2027-08-15", "광복절");
		put(days, "2027-08-16", "대체공휴일(광복절)");
		put(days, "2027-09-14", "추석");
		put(days, "2027-09-15", "추석");
		put(days, "2027-09-16", "추석");
		put(days, "2027-10-03", "개천절");
		put(days, "2027-10-04", "대체공휴일(개천절)");
		put(days, "2027-10-09", "한글날");
		put(days, "2027-10-11", "대체공휴일(한글날)");
		put(days, "2027-12-25", "성탄절");
		put(days, "2027-12-27", "대체공휴일(성탄절)");

		return Map.copyOf(days);
	}

	private static void put(Map<LocalDate, String> days, String date, String name) {
		days.put(LocalDate.parse(date), name);
	}

}
