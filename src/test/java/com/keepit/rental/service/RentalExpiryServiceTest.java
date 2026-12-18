package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.user.entity.User;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

class RentalExpiryServiceTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	/** 신청 시각. 응답 기한은 여기에 48시간을 더한 11/13 10:00이 된다. */
	private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 11, 11, 10, 0);
	/** 기한이 한 시간 지난 시각. */
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 13, 11, 0);
	private static final RentalPeriod PERIOD =
			new RentalPeriod(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22));

	private final RentalRepository rentalRepository = mock(RentalRepository.class);
	private final RentalStatusLogRepository statusLogRepository = mock(RentalStatusLogRepository.class);
	private final Clock clock = Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
	private final RentalExpiryService service =
			new RentalExpiryService(rentalRepository, statusLogRepository, clock);

	private Clothing clothing;
	private User borrower;

	@BeforeEach
	void setUp() {
		User owner = user(1L, "주인");
		borrower = user(2L, "대여자");
		clothing = Clothing.builder()
				.owner(owner)
				.title("하객룩 원피스")
				.rentalFee(15000)
				.deliveryAvailable(false)
				.laundryBy(LaundryBy.BORROWER)
				.laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
	}

	private static User user(Long id, String nickname) {
		User user = User.builder().kakaoId("kakao-" + id).nickname(nickname).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private Rental overdueRequest() {
		return Rental.request(clothing, borrower, PERIOD, TradeMethod.DIRECT, REQUESTED_AT);
	}

	@Test
	void 기한이_지난_신청을_만료로_바꾸고_이력을_남긴다() {
		Rental first = overdueRequest();
		Rental second = overdueRequest();
		when(rentalRepository.findAllByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
				eq(RentalStatus.REQUESTED), any(LocalDateTime.class), any(Pageable.class)))
				.thenReturn(List.of(first, second));

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isEqualTo(2);
		assertThat(first.getStatus()).isEqualTo(RentalStatus.EXPIRED);
		assertThat(second.getStatus()).isEqualTo(RentalStatus.EXPIRED);

		ArgumentCaptor<List<RentalStatusLog>> captor = ArgumentCaptor.captor();
		verify(statusLogRepository).saveAll(captor.capture());
		assertThat(captor.getValue()).hasSize(2)
				.allSatisfy(log -> {
					assertThat(log.getFromStatus()).isEqualTo(RentalStatus.REQUESTED);
					assertThat(log.getToStatus()).isEqualTo(RentalStatus.EXPIRED);
					assertThat(log.getActorType()).isEqualTo(ActorType.SYSTEM);
					assertThat(log.getActor()).isNull();
				});
	}

	@Test
	void 만료할_신청이_없으면_아무것도_저장하지_않는다() {
		when(rentalRepository.findAllByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
				eq(RentalStatus.REQUESTED), any(LocalDateTime.class), any(Pageable.class)))
				.thenReturn(List.of());

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isZero();
		verify(statusLogRepository, never()).saveAll(any());
	}

	@Test
	void 주입받은_시각과_신청_상태로_한_번에_가져올_만큼만_조회한다() {
		when(rentalRepository.findAllByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
				any(RentalStatus.class), any(LocalDateTime.class), any(Pageable.class)))
				.thenReturn(List.of());

		service.expireOverdueRequests();

		verify(rentalRepository).findAllByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
				RentalStatus.REQUESTED, NOW, PageRequest.of(0, RentalExpiryService.MAX_PER_RUN));
	}

	@Test
	void 고정된_시계를_쓰므로_기한_판정_기준이_흔들리지_않는다() {
		// 기한(신청 + 48시간)이 지난 시각으로 고정돼 있어야 배치가 대상을 찾는다.
		assertThat(LocalDateTime.now(clock)).isEqualTo(NOW);
		assertThat(overdueRequest().isExpiredAt(LocalDateTime.now(clock))).isTrue();
		assertThat(Instant.now(clock)).isEqualTo(NOW.atZone(SEOUL).toInstant());
	}

}
