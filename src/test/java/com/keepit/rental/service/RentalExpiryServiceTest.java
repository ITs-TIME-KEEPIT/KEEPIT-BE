package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.user.entity.User;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class RentalExpiryServiceTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	/** 신청 시각. 응답 기한은 여기에 48시간을 더한 11/13 10:00이 된다. */
	private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 11, 11, 10, 0);
	/** 기한이 한 시간 지난 시각. */
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 13, 11, 0);
	private static final RentalPeriod PERIOD =
			new RentalPeriod(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22));
	private static final Long CLOTHING_ID = 10L;

	private final RentalRepository rentalRepository = mock(RentalRepository.class);
	private final RentalStatusLogRepository statusLogRepository = mock(RentalStatusLogRepository.class);
	private final RentalSupportRepository supportRepository = mock(RentalSupportRepository.class);
	private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
	private final NotificationService notificationService = mock(NotificationService.class);
	private final Clock clock = Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
	private final RentalExpiryService service = new RentalExpiryService(
			rentalRepository, statusLogRepository, supportRepository, transactionManager, clock, notificationService);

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
		ReflectionTestUtils.setField(clothing, "id", CLOTHING_ID);

		// 기본 동작: 옷 id를 찾을 수 있고, 옷 행 잠금도 성공한다.
		when(rentalRepository.findClothingIdById(anyLong())).thenReturn(Optional.of(CLOTHING_ID));
		when(supportRepository.findClothingForUpdate(CLOTHING_ID)).thenReturn(Optional.of(clothing));
	}

	private static User user(Long id, String nickname) {
		User user = User.builder().kakaoId("kakao-" + id).nickname(nickname).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private Rental overdueRequest() {
		return Rental.request(clothing, borrower, PERIOD, TradeMethod.DIRECT, REQUESTED_AT);
	}

	private void givenOverdueIds(Long... ids) {
		when(rentalRepository.findOverdueRequestIds(
				eq(RentalStatus.REQUESTED), any(LocalDateTime.class), any(Pageable.class)))
				.thenReturn(List.of(ids));
	}

	@Test
	void 기한이_지난_신청을_만료로_바꾸고_이력을_남긴다() {
		Rental first = overdueRequest();
		Rental second = overdueRequest();
		givenOverdueIds(1L, 2L);
		when(rentalRepository.findById(1L)).thenReturn(Optional.of(first));
		when(rentalRepository.findById(2L)).thenReturn(Optional.of(second));

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isEqualTo(2);
		assertThat(first.getStatus()).isEqualTo(RentalStatus.EXPIRED);
		assertThat(second.getStatus()).isEqualTo(RentalStatus.EXPIRED);

		ArgumentCaptor<RentalStatusLog> captor = ArgumentCaptor.captor();
		verify(statusLogRepository, times(2)).save(captor.capture());
		assertThat(captor.getAllValues()).allSatisfy(log -> {
			assertThat(log.getFromStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(log.getToStatus()).isEqualTo(RentalStatus.EXPIRED);
			assertThat(log.getActorType()).isEqualTo(ActorType.SYSTEM);
			assertThat(log.getActor()).isNull();
		});
	}

	@Test
	void 만료할_신청이_없으면_아무것도_저장하지_않는다() {
		givenOverdueIds();

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isZero();
		verify(supportRepository, never()).findClothingForUpdate(anyLong());
		verify(statusLogRepository, never()).save(any());
	}

	@Test
	void 옷_행을_먼저_잠근_뒤에_신청을_읽는다() {
		givenOverdueIds(1L);
		when(rentalRepository.findById(1L)).thenReturn(Optional.of(overdueRequest()));

		service.expireOverdueRequests();

		// 수락·취소와 같은 순서여야 교착 없이 한 줄로 선다.
		InOrder inOrder = inOrder(supportRepository, rentalRepository);
		inOrder.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
		inOrder.verify(rentalRepository).findById(1L);
	}

	@Test
	void 잠그는_사이에_수락된_신청은_건너뛴다() {
		Rental accepted = overdueRequest();
		accepted.accept(REQUESTED_AT);
		givenOverdueIds(1L);
		when(rentalRepository.findById(1L)).thenReturn(Optional.of(accepted));

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isZero();
		assertThat(accepted.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		verify(statusLogRepository, never()).save(any());
	}

	@Test
	void 잠그는_사이에_취소된_신청은_건너뛴다() {
		Rental canceled = overdueRequest();
		canceled.cancel(ActorType.BORROWER, null);
		givenOverdueIds(1L);
		when(rentalRepository.findById(1L)).thenReturn(Optional.of(canceled));

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isZero();
		assertThat(canceled.getStatus()).isEqualTo(RentalStatus.CANCELED);
		verify(statusLogRepository, never()).save(any());
	}

	@Test
	void 옷이_사라졌으면_건너뛴다() {
		givenOverdueIds(1L);
		when(supportRepository.findClothingForUpdate(CLOTHING_ID)).thenReturn(Optional.empty());

		int expiredCount = service.expireOverdueRequests();

		assertThat(expiredCount).isZero();
		verify(rentalRepository, never()).findById(anyLong());
		verify(statusLogRepository, never()).save(any());
	}

	@Test
	void 한_건이_실패해도_나머지는_계속_만료한다() {
		Rental second = overdueRequest();
		givenOverdueIds(1L, 2L);
		when(rentalRepository.findClothingIdById(1L)).thenThrow(new IllegalStateException("잠금 실패"));
		when(rentalRepository.findById(2L)).thenReturn(Optional.of(second));

		int expiredCount = service.expireOverdueRequests();

		// 앞 건에서 예외가 나도 반복문이 멈추지 않는다.
		assertThat(expiredCount).isEqualTo(1);
		assertThat(second.getStatus()).isEqualTo(RentalStatus.EXPIRED);
		verify(statusLogRepository, times(1)).save(any());
	}

	@Test
	void 주입받은_시각과_신청_상태로_한_번에_가져올_만큼만_조회한다() {
		givenOverdueIds();

		service.expireOverdueRequests();

		verify(rentalRepository).findOverdueRequestIds(
				RentalStatus.REQUESTED, NOW, PageRequest.of(0, RentalExpiryService.MAX_PER_RUN));
	}

}
