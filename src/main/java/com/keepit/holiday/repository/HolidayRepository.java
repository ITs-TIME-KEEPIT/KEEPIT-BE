package com.keepit.holiday.repository;

import com.keepit.holiday.entity.Holiday;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 연휴 일정 저장소. 연휴 택배 안내 팝업(RENT-410)에 쓴다.
 *
 * <p>여기 담기는 건 "쉬는 날"이 아니라 <b>택배가 밀리는 구간</b>이다. 달력에 빨간 날을 칠하는 공휴일은
 * {@link com.keepit.holiday.PublicHolidayCalendar}가 따로 들고 있다. 이 표에는 택배 접수 마감일처럼
 * 택배사 공지를 보고 사람이 채워야 하는 값이 들어가서 DB에 둔다.
 */
public interface HolidayRepository extends JpaRepository<Holiday, Integer> {

	/**
	 * 구간 [from, to]와 하루라도 겹치는 연휴를 시작일 순으로 찾는다.
	 * 안내를 띄울지는 "연휴 시작 14일 전"까지 따져야 해서, 넉넉히 가져온 뒤 호출하는 쪽에서 추린다.
	 */
	List<Holiday> findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(LocalDate to, LocalDate from);

}
