package com.keepit.holiday.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.global.config.JpaConfig;
import com.keepit.holiday.entity.Holiday;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Flyway V12 연휴 시드가 들어갔는지, 겹침 조회가 기대대로 도는지 확인한다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class})
@ActiveProfiles("test")
class HolidaySeedTest {

	@Autowired
	private HolidayRepository holidayRepository;

	@Test
	@DisplayName("출시 뒤 처음 걸리는 설·추석 연휴가 들어 있다")
	void 연휴_시드() {
		List<Holiday> holidays = holidayRepository.findAll();

		assertThat(holidays).extracting(Holiday::getName).contains("설날 연휴", "추석 연휴");
		assertThat(holidays)
				.filteredOn(holiday -> "설날 연휴".equals(holiday.getName()))
				.singleElement()
				.satisfies(holiday -> {
					assertThat(holiday.getStartDate()).isEqualTo(LocalDate.of(2027, 2, 6));
					assertThat(holiday.getEndDate()).isEqualTo(LocalDate.of(2027, 2, 9));
					// 택배 접수 마감일은 택배사 공지가 나온 뒤에 채운다
					assertThat(holiday.getDeliveryCutoffDate()).isNull();
				});
	}

	@Test
	@DisplayName("구간이 하루라도 겹치면 찾고, 스치지 않으면 못 찾는다")
	void 겹침_조회() {
		// 설 연휴 마지막 날에 하루 걸친다
		assertThat(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(
				LocalDate.of(2027, 2, 12), LocalDate.of(2027, 2, 9)))
				.extracting(Holiday::getName).containsExactly("설날 연휴");

		// 연휴가 끝난 다음 날부터는 안 걸린다
		assertThat(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(
				LocalDate.of(2027, 2, 12), LocalDate.of(2027, 2, 10)))
				.isEmpty();
	}

	@Test
	@DisplayName("여러 연휴에 걸치면 시작일 순서로 나온다")
	void 시작일_순서() {
		List<Holiday> holidays = holidayRepository
				.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(
						LocalDate.of(2027, 12, 31), LocalDate.of(2027, 1, 1));

		assertThat(holidays).extracting(Holiday::getName).containsExactly("설날 연휴", "추석 연휴");
	}

}
