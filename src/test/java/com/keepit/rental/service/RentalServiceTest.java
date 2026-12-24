package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.global.config.ClockConfig;
import com.keepit.holiday.PublicHolidayCalendar;
import com.keepit.holiday.entity.Holiday;
import com.keepit.holiday.repository.HolidayRepository;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.dto.RentalAcceptResult;
import com.keepit.rental.dto.RentalAvailabilityResponse;
import com.keepit.rental.dto.RentalDetailResponse;
import com.keepit.rental.dto.RentalQuoteResponse;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.RentalNextAction;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalPhotoRepository;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.fixture.DeletedUserFixture;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RentalServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 11, 10, 0);
	private static final Clock CLOCK = Clock.fixed(NOW.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);
	private static final Long CLOTHING_ID = 10L;

	@Mock
	private RentalRepository rentalRepository;
	@Mock
	private RentalStatusLogRepository statusLogRepository;
	@Mock
	private RentalSupportRepository supportRepository;
	@Mock
	private RentalPhotoRepository rentalPhotoRepository;
	@Mock
	private ImageFileStorage imageFileStorage;
	@Mock
	private NotificationService notificationService;

	private RentalService rentalService;
	private User owner;
	private User borrower;
	private User otherBorrower;
	private Clothing clothing;

	@BeforeEach
	void setUp() {
		rentalService = newRentalService(CLOCK);
		owner = user(1L);
		borrower = user(2L);
		otherBorrower = user(3L);
		clothing = Clothing.builder()
				.owner(owner).title("하객룩 원피스").rentalFee(15000)
				.deliveryAvailable(true).deliveryFee(3500)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
		ReflectionTestUtils.setField(clothing, "id", CLOTHING_ID);

		when(supportRepository.findUser(2L)).thenReturn(Optional.of(borrower));
		when(supportRepository.findUser(3L)).thenReturn(Optional.of(otherBorrower));
		when(supportRepository.findClothing(CLOTHING_ID)).thenReturn(Optional.of(clothing));
		when(supportRepository.findClothingForUpdate(CLOTHING_ID)).thenReturn(Optional.of(clothing));
		// 기존 신청·수락 테스트에서는 잠금 시점에도 양쪽 회원이 활동 중이다.
		when(supportRepository.lockUserStatuses(List.of(2L))).thenReturn(Map.of(2L, UserStatus.ACTIVE));
		when(supportRepository.lockUserStatuses(List.of(1L, 2L)))
				.thenReturn(Map.of(1L, UserStatus.ACTIVE, 2L, UserStatus.ACTIVE));
		when(supportRepository.findUnavailablePeriods(CLOTHING_ID)).thenReturn(List.of());
		when(rentalRepository.findAllByClothingIdAndStatusIn(eq(CLOTHING_ID), anyCollection())).thenReturn(List.of());
		when(rentalRepository.findClothingIdById(any())).thenReturn(Optional.of(CLOTHING_ID));
		// 기본은 모든 단계 사진이 다 올라와 있는 상태. 사진이 없는 경우는 해당 테스트에서 바꾼다
		when(rentalPhotoRepository.findPartsOfStage(any(), any()))
				.thenReturn(List.of(PhotoPart.FRONT, PhotoPart.BACK, PhotoPart.LABEL));
	}

	@Mock
	private HolidayRepository holidayRepository;

	private RentalService newRentalService(Clock clock) {
		// 조회 시각을 바꿔도 같은 저장소 픽스처를 사용한다.
		return new RentalService(rentalRepository, statusLogRepository, supportRepository,
				rentalPhotoRepository, new RentalSchedulePolicy(),
				new HolidayDeliveryNoticePolicy(holidayRepository), clock, imageFileStorage,
				new PublicHolidayCalendar(), notificationService);
	}

	private static User user(Long id) {
		User user = User.builder().kakaoId("kakao-" + id).nickname("회원" + id).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private static RentalPeriod period(int startDay, int endDay) {
		return new RentalPeriod(LocalDate.of(2026, 11, startDay), LocalDate.of(2026, 11, endDay));
	}

	private Rental requested(Long id, User who, RentalPeriod period, TradeMethod tradeMethod) {
		Rental rental = Rental.request(clothing, who, period, tradeMethod, NOW);
		ReflectionTestUtils.setField(rental, "id", id);
		return rental;
	}

	private Rental accepted(Long id, User who, RentalPeriod period, TradeMethod tradeMethod) {
		Rental rental = requested(id, who, period, tradeMethod);
		rental.accept(NOW);
		return rental;
	}

	private void givenReservations(Rental... rentals) {
		when(rentalRepository.findAllByClothingIdAndStatusIn(CLOTHING_ID, RentalSchedulePolicy.RESERVED_STATUSES))
				.thenReturn(List.of(rentals));
	}

	private void givenPendingRequests(Rental... rentals) {
		when(rentalRepository.findAllByClothingIdAndStatusIn(eq(CLOTHING_ID),
				eq(java.util.EnumSet.of(RentalStatus.REQUESTED)))).thenReturn(List.of(rentals));
	}

	private static void assertError(Runnable action, RentalErrorCode expected) {
		assertThatThrownBy(action::run).extracting("responseCode").isEqualTo(expected);
	}

	@Nested
	class 신청 {

		@ParameterizedTest
		@CsvSource({"1, 1, 2", "4, 2, 4"})
		void 옷을_잠근_뒤_주인과_신청자를_ID_순으로_함께_잠그고_신청자만_검사한다(
				Long ownerId, Long firstId, Long secondId) {
			// 주인 ID가 신청자 ID보다 작거나 커도 주인의 탈퇴 상태로 신청을 막지 않는다.
			ReflectionTestUtils.setField(owner, "id", ownerId);
			List<Long> orderedIds = List.of(firstId, secondId);
			when(supportRepository.lockUserStatuses(orderedIds))
					.thenReturn(Map.of(ownerId, UserStatus.DELETED, borrower.getId(), UserStatus.ACTIVE));

			rentalService.request(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT, true);

			// 신청 저장 전에 두 회원을 한 번에 잠가 수락과 잠금 순서를 맞춘다.
			InOrder order = inOrder(supportRepository, rentalRepository);
			order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			order.verify(supportRepository).lockUserStatuses(orderedIds);
			order.verify(rentalRepository).save(any(Rental.class));
			verify(supportRepository).lockUserStatuses(any());
		}

		@Test
		void 신청자_엔티티가_활성이어도_잠금_조회에서_탈퇴했으면_신청을_저장하지_않는다() {
			// 캐시된 회원과 잠근 행의 상태가 다른 상황을 재현한다.
			when(supportRepository.lockUserStatuses(any()))
					.thenReturn(Map.of(1L, UserStatus.ACTIVE, 2L, UserStatus.DELETED));

			assertThatThrownBy(() -> rentalService.request(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT, true))
					.isInstanceOfSatisfying(RentalException.class, e ->
							assertThat(e.getResponseCode().getCode()).isEqualTo("RENTAL_409_8"));
			verify(rentalRepository, never()).save(any());
			verifyNoInteractions(statusLogRepository);
		}

		@Test
		void 신청하면_대여와_처음_이력을_저장한다() {
			rentalService.request(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT, true);

			ArgumentCaptor<Rental> saved = ArgumentCaptor.forClass(Rental.class);
			verify(rentalRepository).save(saved.capture());
			assertThat(saved.getValue().getStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(saved.getValue().getBorrower()).isSameAs(borrower);
			ArgumentCaptor<RentalStatusLog> log = ArgumentCaptor.forClass(RentalStatusLog.class);
			verify(statusLogRepository).save(log.capture());
			assertThat(log.getValue().getToStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@Test
		void 이용_규칙에_동의하지_않으면_신청할_수_없다() {
			assertError(() -> rentalService.request(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT, false),
					RentalErrorCode.RULES_NOT_AGREED);
			verify(rentalRepository, never()).save(any());
		}

		@Test
		void 수락된_예약과_겹치면_신청할_수_없다() {
			givenReservations(accepted(100L, otherBorrower, period(20, 22), TradeMethod.DIRECT));

			assertError(() -> rentalService.request(2L, CLOTHING_ID, period(22, 24), TradeMethod.DIRECT, true),
					RentalErrorCode.RENTAL_PERIOD_ALREADY_RESERVED);
			verify(rentalRepository, never()).save(any());
		}

		@Test
		void 신청도_예약_조회_전에_옷_행부터_잠근다() {
			rentalService.request(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT, true);

			// 잠금 없이 검사하면, 검사와 저장 사이에 수락된 다른 신청이 이 신청을 무효 처리하지 못한다
			InOrder order = inOrder(supportRepository, rentalRepository);
			order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			order.verify(rentalRepository).findAllByClothingIdAndStatusIn(CLOTHING_ID,
					RentalSchedulePolicy.RESERVED_STATUSES);
			order.verify(rentalRepository).save(any(Rental.class));
		}

		@Test
		void 없는_옷이면_404() {
			when(supportRepository.findClothing(99L)).thenReturn(Optional.empty());

			assertError(() -> rentalService.request(2L, 99L, period(20, 22), TradeMethod.DIRECT, true),
					RentalErrorCode.CLOTHING_NOT_FOUND);
		}

	}

	@Nested
	class 비용_확인 {

		@Test
		void 택배는_대여료에_보내는_택배비를_더하고_반납_택배비는_따로_안내한다() {
			RentalQuoteResponse quote = rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DELIVERY);

			assertThat(quote.rentalFee()).isEqualTo(15000);
			assertThat(quote.deliveryFee()).isEqualTo(3500);
			assertThat(quote.totalFee()).isEqualTo(18500);
			assertThat(quote.returnDeliveryPaidByBorrower()).isTrue();
			assertThat(quote.rentalDays()).isEqualTo(3);
		}

		@Test
		void 직거래는_대여료만_낸다() {
			RentalQuoteResponse quote = rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT);

			assertThat(quote.deliveryFee()).isNull();
			assertThat(quote.totalFee()).isEqualTo(15000);
			assertThat(quote.returnDeliveryPaidByBorrower()).isFalse();
		}

		@Test
		void 택배가_연휴에_걸리면_안내가_함께_담긴다() {
			// 어떤 날짜가 연휴에 걸리는지는 HolidayDeliveryNoticePolicyTest가 본다.
			// 여기서는 비용 확인 응답에 안내가 실려 오는지만 본다
			when(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any()))
					.thenReturn(List.of(Holiday.builder()
							.name("연휴")
							.startDate(LocalDate.of(2026, 11, 20))
							.endDate(LocalDate.of(2026, 11, 22))
							.build()));

			RentalQuoteResponse quote = rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DELIVERY);

			assertThat(quote.holidayDeliveryNotice()).isNotNull();
			assertThat(quote.holidayDeliveryNotice().name()).isEqualTo("연휴");
			// 비용은 안내와 상관없이 그대로다
			assertThat(quote.totalFee()).isEqualTo(18500);
		}

		@Test
		void 연휴_조회가_실패해도_비용은_그대로_내려간다() {
			// 안내는 덤이라 못 가져와도 금액까지 막으면 안 된다
			when(holidayRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDate(any(), any()))
					.thenThrow(new org.springframework.dao.DataAccessResourceFailureException("연휴 조회 실패"));

			RentalQuoteResponse quote = rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DELIVERY);

			assertThat(quote.holidayDeliveryNotice()).isNull();
			assertThat(quote.totalFee()).isEqualTo(18500);
		}

		@Test
		void 직거래에는_연휴_안내가_담기지_않는다() {
			RentalQuoteResponse quote = rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT);

			assertThat(quote.holidayDeliveryNotice()).isNull();
		}

		@Test
		void 비용_확인은_저장하지_않는다() {
			rentalService.quote(2L, CLOTHING_ID, period(20, 22), TradeMethod.DIRECT);

			verify(rentalRepository, never()).save(any());
			verify(statusLogRepository, never()).save(any());
		}

	}

	@Nested
	class 수락 {

		@Test
		void 옷과_신청을_읽은_다음_두_참여자를_잠그고_수락한다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));
			rentalService.accept(1L, 1L);

			// 옷을 먼저 잠그고, 신청을 읽은 뒤 참여자 상태가 확인되어야 이력을 저장한다.
			InOrder order = inOrder(supportRepository, rentalRepository, statusLogRepository);
			order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			order.verify(rentalRepository).findById(1L);
			order.verify(supportRepository).lockUserStatuses(List.of(1L, 2L));
			order.verify(statusLogRepository).saveAll(anyIterable());
		}

		@ParameterizedTest
		@ValueSource(longs = {1L, 2L})
		void 잠근_주인이나_대여자가_탈퇴했으면_수락과_다른_신청의_무효화를_막는다(Long deletedId) {
			// 두 참여자의 엔티티는 여전히 ACTIVE지만 잠금 조회 결과만 DELETED로 둔다.
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			Rental overlapping = requested(2L, otherBorrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));
			givenPendingRequests(target, overlapping);
			when(supportRepository.lockUserStatuses(List.of(1L, 2L, 3L)))
					.thenReturn(Map.of(deletedId, UserStatus.DELETED, 3L - deletedId, UserStatus.ACTIVE,
							3L, UserStatus.ACTIVE));

			assertThatThrownBy(() -> rentalService.accept(1L, 1L))
					.isInstanceOfSatisfying(RentalException.class, e -> {
						assertThat(e.getResponseCode().getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
						assertThat(e.getResponseCode().getCode()).isEqualTo("RENTAL_409_8");
						assertThat(e.getMessage()).isEqualTo("거래 참여자의 회원 상태로 인해 거래를 진행할 수 없습니다.");
					});
			assertThat(target.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(target.getAcceptedAt()).isNull();
			assertThat(overlapping.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			verifyNoInteractions(statusLogRepository);
		}

		@Test
		void 제삼자에게는_참여자_탈퇴_여부를_조회하지_않고_권한_오류를_반환한다() {
			// 잠금 결과가 탈퇴여도 권한 없는 요청에는 기존 403이 우선한다.
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));
			when(supportRepository.lockUserStatuses(List.of(1L, 2L)))
					.thenReturn(Map.of(1L, UserStatus.ACTIVE, 2L, UserStatus.DELETED));

			assertError(() -> rentalService.accept(3L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			verify(supportRepository, never()).lockUserStatuses(any());
			assertThat(target.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			verifyNoInteractions(statusLogRepository);
		}

		@Test
		void 수락하면_옷을_잠그고_겹치는_다른_신청만_무효로_만든다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			Rental overlapping = requested(2L, otherBorrower, period(21, 23), TradeMethod.DIRECT);
			Rental tooClose = requested(3L, otherBorrower, period(23, 24), TradeMethod.DIRECT);
			Rental farAway = requested(4L, otherBorrower, period(26, 27), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));
			givenPendingRequests(target, overlapping, tooClose, farAway);

			// 무효 대상 대여자가 여러 건을 신청했어도 한 번만 잠그고, 탈퇴 상태여도 수락한다.
			when(supportRepository.lockUserStatuses(List.of(1L, 2L, 3L)))
					.thenReturn(Map.of(1L, UserStatus.ACTIVE, 2L, UserStatus.ACTIVE, 3L, UserStatus.DELETED));

			RentalAcceptResult result = rentalService.accept(1L, 1L);

			verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(overlapping.getStatus()).isEqualTo(RentalStatus.INVALIDATED);
			assertThat(tooClose.getStatus()).isEqualTo(RentalStatus.INVALIDATED);
			assertThat(farAway.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(result.invalidatedRentalIds()).containsExactly(2L, 3L);
			verify(statusLogRepository).saveAll(anyIterable());
		}

		@Test
		void 주인이_아니면_수락할_수_없다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			assertError(() -> rentalService.accept(3L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			verify(statusLogRepository, never()).saveAll(anyIterable());
		}

		@Test
		void 신청을_읽기_전에_옷_행부터_잠근다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.accept(1L, 1L);

			// 잠금 전에 신청을 읽어 두면 다른 트랜잭션이 바꾼 상태를 못 보고 덮어쓸 수 있다
			InOrder order = inOrder(rentalRepository, supportRepository);
			order.verify(rentalRepository).findClothingIdById(1L);
			order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			order.verify(rentalRepository).findById(1L);
		}

		@Test
		void 그사이_겹치는_예약이_수락됐으면_수락할_수_없다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));
			givenReservations(accepted(9L, otherBorrower, period(22, 23), TradeMethod.DIRECT));

			assertError(() -> rentalService.accept(1L, 1L), RentalErrorCode.RENTAL_PERIOD_ALREADY_RESERVED);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@Test
		void 없는_신청이면_404() {
			when(rentalRepository.findClothingIdById(5L)).thenReturn(Optional.empty());

			assertError(() -> rentalService.accept(1L, 5L), RentalErrorCode.RENTAL_NOT_FOUND);
		}

	}

	@Nested
	class 거절과_취소 {

		@Test
		void 주인이_거절하면_이력을_저장한다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.reject(1L, 1L, RejectReason.TOO_FAR, null);

			assertThat(target.getStatus()).isEqualTo(RentalStatus.REJECTED);
			verify(statusLogRepository).save(any(RentalStatusLog.class));
		}

		@Test
		void 신청자는_거절할_수_없다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			assertError(() -> rentalService.reject(2L, 1L, RejectReason.TOO_FAR, null),
					RentalErrorCode.RENTAL_ACCESS_DENIED);
		}

		@Test
		void 신청자가_수락_전에_취소한다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.cancel(2L, 1L, null);

			assertThat(target.getStatus()).isEqualTo(RentalStatus.CANCELED);
			assertThat(target.getCanceledBy()).isEqualTo(ActorType.BORROWER);
		}

		@Test
		void 주인은_수락_전_취소를_할_수_없다() {
			Rental target = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			assertError(() -> rentalService.cancel(1L, 1L, "사정이 생겼어요"), RentalErrorCode.RENTAL_ACCESS_DENIED);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@ParameterizedTest
		@CsvSource({"1, OWNER", "2, BORROWER"})
		void 수락_후에는_양쪽_모두_사유를_적어_취소한다(Long userId, ActorType expectedActor) {
			Rental target = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.cancel(userId, 1L, "사정이 생겼어요");

			assertThat(target.getStatus()).isEqualTo(RentalStatus.CANCELED);
			assertThat(target.getCanceledBy()).isEqualTo(expectedActor);
			assertThat(target.getCancelReason()).isEqualTo("사정이 생겼어요");
			ArgumentCaptor<RentalStatusLog> log = ArgumentCaptor.forClass(RentalStatusLog.class);
			verify(statusLogRepository).save(log.capture());
			assertThat(log.getValue().getFromStatus()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(log.getValue().getActorType()).isEqualTo(expectedActor);
		}

		@Test
		void 수락_후_취소에_사유가_없으면_취소할_수_없다() {
			Rental target = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			assertError(() -> rentalService.cancel(2L, 1L, null), RentalErrorCode.CANCEL_REASON_REQUIRED);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
			verify(statusLogRepository, never()).save(any());
		}

		@Test
		void 당사자가_아니면_취소할_수_없다() {
			Rental target = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			assertError(() -> rentalService.cancel(3L, 1L, "사정이 생겼어요"), RentalErrorCode.RENTAL_ACCESS_DENIED);
			assertThat(target.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 취소도_옷을_잠근_뒤_신청을_읽는다() {
			Rental target = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.cancel(2L, 1L, "사정이 생겼어요");

			// 같은 옷의 수락·거절과 같은 순서로 잠가야 서로 기다린다
			InOrder order = inOrder(rentalRepository, supportRepository);
			order.verify(rentalRepository).findClothingIdById(1L);
			order.verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			order.verify(rentalRepository).findById(1L);
		}

		@Test
		void 수락된_거래를_취소하면_그_기간이_다시_비어_날짜를_막지_않는다() {
			Rental target = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(target));

			rentalService.cancel(1L, 1L, "사정이 생겼어요");

			// 취소된 거래는 예약 상태 집합에서 빠지므로 같은 기간을 다시 신청할 수 있다
			assertThat(RentalSchedulePolicy.RESERVED_STATUSES).doesNotContain(target.getStatus());
		}

	}

	@Nested
	class 대여_가능_일정 {

		@Test
		void 조회_구간의_공휴일을_함께_준다() {
			RentalAvailabilityResponse response = rentalService.getAvailability(CLOTHING_ID,
					LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 26));

			// 공휴일은 달력 표시용이라 막힌 날짜 목록과 따로 간다
			assertThat(response.holidays())
					.extracting(RentalAvailabilityResponse.PublicHolidayDate::date,
							RentalAvailabilityResponse.PublicHolidayDate::name)
					.containsExactly(org.assertj.core.api.Assertions.tuple(LocalDate.of(2026, 12, 25), "성탄절"));
			assertThat(response.directUnavailableDates()).isEmpty();
		}

		@Test
		void 거래_방식별로_막힌_날짜와_사유를_준다() {
			when(supportRepository.findUnavailablePeriods(CLOTHING_ID)).thenReturn(List.of(period(14, 14)));
			givenReservations(accepted(9L, otherBorrower, period(20, 22), TradeMethod.DIRECT));

			RentalAvailabilityResponse response = rentalService.getAvailability(CLOTHING_ID,
					LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 27));

			assertThat(response.directUnavailableDates())
					.extracting(d -> d.date().getDayOfMonth() + ":" + d.reason())
					.containsExactly("14:OWNER_BLOCKED", "19:RESERVED", "20:RESERVED", "21:RESERVED",
							"22:RESERVED", "23:RESERVED");
			// 택배는 앞뒤 2일 배송까지 피해야 해서 더 넓게 막힌다
			assertThat(response.deliveryUnavailableDates())
					.extracting(d -> d.date().getDayOfMonth())
					.containsExactly(12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25);
			assertThat(response.rentable()).isTrue();
			assertThat(response.maxRentalDays()).isEqualTo(7);
		}

		@Test
		void 구간을_안_주면_오늘부터_60일() {
			RentalAvailabilityResponse response = rentalService.getAvailability(CLOTHING_ID, null, null);

			assertThat(response.from()).isEqualTo(LocalDate.of(2026, 11, 11));
			assertThat(response.to()).isEqualTo(LocalDate.of(2027, 1, 9));
		}

		@Test
		void 오늘_이전은_오늘부터_보여준다() {
			RentalAvailabilityResponse response = rentalService.getAvailability(CLOTHING_ID,
					LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 20));

			assertThat(response.from()).isEqualTo(LocalDate.of(2026, 11, 11));
		}

		@Test
		void 조회_구간은_최대_92일이다() {
			assertError(() -> rentalService.getAvailability(CLOTHING_ID,
					LocalDate.of(2026, 11, 11), LocalDate.of(2027, 2, 11)),
					RentalErrorCode.AVAILABILITY_RANGE_TOO_LONG);
		}

	}

	@Nested
	class 거래_진행 {

		/** 수락까지 끝난 거래를 서비스가 찾을 수 있게 해 둔다 */
		private Rental givenAccepted(Long id) {
			Rental rental = accepted(id, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(id)).thenReturn(Optional.of(rental));
			return rental;
		}

		@Test
		void 전달은_주인만_할_수_있고_옷을_잠근_뒤_처리한다() {
			Rental rental = givenAccepted(1L);

			rentalService.handOver(1L, 1L);

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.HANDED_OVER);
			verify(supportRepository).findClothingForUpdate(CLOTHING_ID);
			verify(statusLogRepository).save(any(RentalStatusLog.class));
		}

		@Test
		void 대여자는_전달_처리를_할_수_없다() {
			Rental rental = givenAccepted(1L);

			assertError(() -> rentalService.handOver(2L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 수령과_반납은_대여자만_할_수_있다() {
			Rental rental = givenAccepted(1L);
			rental.handOver(NOW);

			assertError(() -> rentalService.receive(1L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			rentalService.receive(2L, 1L);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.RECEIVED);

			assertError(() -> rentalService.returnItem(1L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			rentalService.returnItem(2L, 1L);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.RETURNED);
		}

		@Test
		void 완료는_주인만_할_수_있고_연락처_숨김_시각을_남긴다() {
			Rental rental = givenAccepted(1L);
			rental.handOver(NOW);
			rental.receive(NOW);
			rental.returnItem(NOW);

			assertError(() -> rentalService.complete(2L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			rentalService.complete(1L, 1L);

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.COMPLETED);
			assertThat(rental.getPhoneHiddenAt()).isEqualTo(NOW.plusDays(7));
		}

		@Test
		void 전달_직전_사진이_없으면_전달할_수_없다() {
			givenAccepted(1L);
			when(rentalPhotoRepository.findPartsOfStage(1L, RentalPhotoStage.HANDOVER)).thenReturn(List.of());

			assertError(() -> rentalService.handOver(1L, 1L), RentalErrorCode.CHECKPOINT_PHOTO_REQUIRED);
			verify(statusLogRepository, never()).save(any(RentalStatusLog.class));
		}

		@Test
		void 필수_부위가_하나라도_빠지면_수령할_수_없다() {
			Rental rental = givenAccepted(1L);
			rental.handOver(NOW);
			when(rentalPhotoRepository.findPartsOfStage(1L, RentalPhotoStage.RECEIVE))
					.thenReturn(List.of(PhotoPart.FRONT, PhotoPart.BACK, PhotoPart.DETAIL));

			assertError(() -> rentalService.receive(2L, 1L), RentalErrorCode.CHECKPOINT_PHOTO_REQUIRED);
		}

		@Test
		void 반납_사진이_없으면_반납할_수_없다() {
			Rental rental = givenAccepted(1L);
			rental.handOver(NOW);
			rental.receive(NOW);
			when(rentalPhotoRepository.findPartsOfStage(1L, RentalPhotoStage.RETURN)).thenReturn(List.of());

			assertError(() -> rentalService.returnItem(2L, 1L), RentalErrorCode.CHECKPOINT_PHOTO_REQUIRED);
		}

		@Test
		void 단계가_틀리면_사진보다_상태_오류가_먼저다() {
			givenAccepted(1L);
			when(rentalPhotoRepository.findPartsOfStage(any(), any())).thenReturn(List.of());

			assertError(() -> rentalService.receive(2L, 1L), RentalErrorCode.INVALID_RENTAL_STATUS);
		}

		@Test
		void 단계를_건너뛰면_상태_오류() {
			givenAccepted(1L);

			assertError(() -> rentalService.receive(2L, 1L), RentalErrorCode.INVALID_RENTAL_STATUS);
		}

	}

	@Nested
	class 받은_신청 {

		@Test
		void 프로필_미완료_신청자는_탈퇴로_표시하지_않고_사진_키도_비워_둔다() {
			// 조회 시점의 회원 상태만 비교할 수 있도록 닉네임과 사진이 없는 활성 회원을 준비한다.
			User pending = User.builder().kakaoId("pending").build();
			ReflectionTestUtils.setField(pending, "id", borrower.getId());
			Rental rental = requested(1L, pending, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findReceivedRequests(owner.getId(), CLOTHING_ID, null)).thenReturn(List.of(rental));

			// 원래 신청자 ID와 null 값을 유지하고 URL 발급은 생략한다.
			var request = rentalService.getReceivedRequests(owner.getId(), CLOTHING_ID, null).get(0);
			assertThat(request.borrowerId()).isEqualTo(borrower.getId());
			assertThat(request.borrowerNickname()).isNull();
			assertThat(request.borrowerProfileImageKey()).isNull();
			verifyNoInteractions(imageFileStorage);
		}
	}

	@Nested
	class 거래_상세 {

		private static final String OWNER_PHONE = "01098765432";
		private static final String OWNER_PHOTO_KEY = "profiles/owner.jpg";
		private static final String OWNER_PHOTO_URL = "/local-images/profiles/owner.jpg";
		private static final String BORROWER_PHONE = "010-1234-5678";
		private static final String BORROWER_PHOTO_KEY = "profiles/borrower.jpg";
		private static final String BORROWER_PHOTO_URL = "/local-images/profiles/borrower.jpg";
		private static final LocalDateTime COMPLETED_AT = NOW.plusDays(11).plusHours(3);

		@BeforeEach
		void setUpProfiles() {
			// 두 회원의 번호와 사진 키를 다르게 채워 조회 방향을 구별한다.
			owner.completeProfile(owner.getNickname(), OWNER_PHONE, OWNER_PHOTO_KEY);
			borrower.completeProfile(borrower.getNickname(), BORROWER_PHONE, BORROWER_PHOTO_KEY);

			// 사진 키마다 저장소에서 반환할 URL을 준비한다.
			when(imageFileStorage.getUrl(OWNER_PHOTO_KEY)).thenReturn(OWNER_PHOTO_URL);
			when(imageFileStorage.getUrl(BORROWER_PHOTO_KEY)).thenReturn(BORROWER_PHOTO_URL);
		}

		private Rental givenAcceptedRental() {
			// 수락한 거래를 상세 조회에서 찾을 수 있게 한다.
			Rental rental = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(rental));
			return rental;
		}

		private void givenRentalWithStatus(RentalStatus status) {
			// 신청 픽스처의 상태를 지정해 만료를 포함한 상세 조회 케이스를 준비한다.
			Rental rental = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			ReflectionTestUtils.setField(rental, "status", status);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(rental));
		}

		private void completeRental(Rental rental) {
			// 전달부터 완료까지 실제 상태 전이를 거쳐 숨김 기한을 기록한다.
			rental.handOver(NOW.plusDays(9));
			rental.receive(NOW.plusDays(9).plusHours(2));
			rental.returnItem(NOW.plusDays(11));
			rental.complete(COMPLETED_AT);
		}

		private Clock fixedClockAt(LocalDateTime now) {
			// 기본 Clock과 같은 시간대에서 조회 시각을 고정한다.
			return Clock.fixed(now.atZone(CLOCK.getZone()).toInstant(), CLOCK.getZone());
		}

		@Test
		void 주인이_보면_역할이_주인이고_다음_할_일을_알려준다() {
			Rental rental = accepted(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(rental));

			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			assertThat(detail.viewerRole()).isEqualTo(ActorType.OWNER);
			assertThat(detail.status()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(detail.nextAction()).isEqualTo(RentalNextAction.HANDOVER);
			assertThat(detail.nextActionBy()).isEqualTo(ActorType.OWNER);
			assertThat(detail.rentalFee()).isEqualTo(15000);
		}

		@Test
		void 대여자가_보면_역할이_대여자다() {
			Rental rental = requested(1L, borrower, period(20, 22), TradeMethod.DIRECT);
			when(rentalRepository.findById(1L)).thenReturn(Optional.of(rental));

			assertThat(rentalService.getDetail(2L, 1L).viewerRole()).isEqualTo(ActorType.BORROWER);
		}

		@Test
		void 주인과_대여자는_각각_거래_상대의_번호와_사진을_본다() {
			// 서로 다른 프로필을 가진 두 회원이 같은 수락 건을 조회한다.
			givenAcceptedRental();
			RentalDetailResponse ownerDetail = rentalService.getDetail(1L, 1L);
			RentalDetailResponse borrowerDetail = rentalService.getDetail(2L, 1L);

			// 양쪽 응답에 상대의 번호 원문과 사진 URL을 각각 돌려주는지 확인한다.
			assertThat(ownerDetail.ownerNickname()).isEqualTo("회원1");
			assertThat(ownerDetail.borrowerNickname()).isEqualTo("회원2");
			assertThat(borrowerDetail.ownerNickname()).isEqualTo("회원1");
			assertThat(borrowerDetail.borrowerNickname()).isEqualTo("회원2");
			assertThat(ownerDetail.counterpartPhone()).isEqualTo(BORROWER_PHONE);
			assertThat(ownerDetail.counterpartProfileImageUrl()).isEqualTo(BORROWER_PHOTO_URL);
			assertThat(borrowerDetail.counterpartPhone()).isEqualTo(OWNER_PHONE);
			assertThat(borrowerDetail.counterpartProfileImageUrl()).isEqualTo(OWNER_PHOTO_URL);
		}

		@ParameterizedTest
		@EnumSource(value = RentalStatus.class, names = {"ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED"})
		void 진행_중에는_번호와_사진을_보여주고_숨김_기한은_비워_둔다(RentalStatus status) {
			// 진행 중인 각 상태에서 옷 주인이 대여자 정보를 조회한다.
			givenRentalWithStatus(status);
			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			// 진행 중에는 상대 정보가 보이고 완료 후 숨김 기한은 아직 없다.
			assertThat(detail.counterpartPhone()).isEqualTo(BORROWER_PHONE);
			assertThat(detail.counterpartProfileImageUrl()).isEqualTo(BORROWER_PHOTO_URL);
			assertThat(detail.phoneHiddenAt()).isNull();
		}

		@ParameterizedTest
		@EnumSource(value = RentalStatus.class, names = {"REQUESTED", "REJECTED", "EXPIRED", "INVALIDATED", "CANCELED"})
		void 수락_전이거나_완료_없이_종료되면_사진만_보여준다(RentalStatus status) {
			// 번호 비공개 상태에서도 사진 키를 가진 대여자를 상대방으로 조회한다.
			givenRentalWithStatus(status);
			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			// 번호와 숨김 기한은 비워 두고 사진 URL은 그대로 제공한다.
			assertThat(detail.counterpartPhone()).isNull();
			assertThat(detail.counterpartProfileImageUrl()).isEqualTo(BORROWER_PHOTO_URL);
			assertThat(detail.phoneHiddenAt()).isNull();
		}

		@ParameterizedTest(name = "숨김 기한 기준 {0}초")
		@CsvSource(value = {"-1, " + BORROWER_PHONE, "0, NULL", "1, NULL"}, nullValues = "NULL")
		void 완료한_거래는_기한_전까지만_번호를_보여주고_숨김_기한은_계속_준다(
				long secondsFromDeadline, String expectedPhone) {
			// 실제 완료 거래를 만들고 숨김 기한 1초 전·정각·1초 뒤의 시계를 준비한다.
			Rental rental = givenAcceptedRental();
			completeRental(rental);
			LocalDateTime expectedPhoneHiddenAt = COMPLETED_AT.plusDays(7);
			Clock clock = fixedClockAt(expectedPhoneHiddenAt.plusSeconds(secondsFromDeadline));

			// 해당 시각에서 번호가 바뀌어도 사진과 저장 기한이 응답에 남는지 확인한다.
			RentalDetailResponse detail = newRentalService(clock).getDetail(1L, 1L);
			assertThat(detail.counterpartPhone()).isEqualTo(expectedPhone);
			assertThat(detail.counterpartProfileImageUrl()).isEqualTo(BORROWER_PHOTO_URL);
			assertThat(detail.phoneHiddenAt()).isEqualTo(expectedPhoneHiddenAt);
		}

		@Test
		void 완료했어도_저장된_숨김_기한이_없으면_번호와_기한을_숨긴다() {
			// 완료 시각은 유지하고 저장된 숨김 기한만 비운 뒤 완료 직후에 조회한다.
			Rental rental = givenAcceptedRental();
			completeRental(rental);
			ReflectionTestUtils.setField(rental, "phoneHiddenAt", null);
			Clock clock = fixedClockAt(COMPLETED_AT.plusSeconds(1));
			RentalDetailResponse detail = newRentalService(clock).getDetail(1L, 1L);

			// 저장 기한이 없으면 번호와 기한은 null이고 사진 URL은 채워진다.
			assertThat(detail.counterpartPhone()).isNull();
			assertThat(detail.phoneHiddenAt()).isNull();
			assertThat(detail.counterpartProfileImageUrl()).isEqualTo(BORROWER_PHOTO_URL);
		}

		@ParameterizedTest
		@ValueSource(longs = {1L, 2L})
		void 완료_7일_안에_탈퇴한_상대는_번호와_사진을_숨기고_URL을_발급하지_않는다(Long deletedId) {
			// 거래가 끝난 다음 탈퇴한 쪽의 개인정보만 지우고, 공개 기한 직전에 조회한다.
			Rental rental = givenAcceptedRental();
			completeRental(rental);
			boolean ownerLeaves = deletedId.equals(owner.getId());
			User deleted = DeletedUserFixture.deletedUser(deletedId, COMPLETED_AT.plusDays(1));
			ReflectionTestUtils.setField(rental, ownerLeaves ? "owner" : "borrower", deleted);
			Clock clock = fixedClockAt(COMPLETED_AT.plusDays(7).minusSeconds(1));

			// 상대 사진이 없으면 저장소에 null 키를 넘기는 호출도 없어야 한다.
			RentalDetailResponse detail = newRentalService(clock).getDetail(ownerLeaves ? borrower.getId() : owner.getId(), 1L);
			assertThat(detail.phoneHiddenAt()).isEqualTo(COMPLETED_AT.plusDays(7));
			assertThat(detail.counterpartPhone()).isNull();
			assertThat(detail.counterpartProfileImageUrl()).isNull();
			verify(imageFileStorage, never()).getUrl(any());
		}

		@ParameterizedTest
		@ValueSource(longs = {1L, 2L})
		void 프로필_미완료_상대는_거래_상세에서_탈퇴로_표시하지_않는다(Long pendingId) {
			// 탈퇴 회원과 똑같이 닉네임이 없지만 상태는 ACTIVE인 상대를 준비한다.
			Rental rental = givenAcceptedRental();
			boolean pendingOwner = pendingId.equals(owner.getId());
			User pending = User.builder().kakaoId("pending").build();
			ReflectionTestUtils.setField(pending, "id", pendingId);
			ReflectionTestUtils.setField(rental, pendingOwner ? "owner" : "borrower", pending);

			// 미등록 닉네임은 null로 유지하고 조회자의 닉네임은 바꾸지 않는다.
			RentalDetailResponse detail = rentalService.getDetail(pendingOwner ? borrower.getId() : owner.getId(), 1L);
			assertThat(detail.ownerNickname()).isEqualTo(pendingOwner ? null : "회원1");
			assertThat(detail.borrowerNickname()).isEqualTo(pendingOwner ? "회원2" : null);
			assertThat(detail.counterpartProfileImageUrl()).isNull();
			verify(imageFileStorage, never()).getUrl(any());
		}

		@Test
		void 탈퇴한_상대의_번호는_진행_중과_완료_직후에도_숨긴다() {
			// 수락 직후 공개되던 번호가 대여자 탈퇴 후에는 보이지 않는지 비교한다.
			Rental rental = givenAcceptedRental();
			assertThat(rentalService.getDetail(1L, 1L).counterpartPhone()).isEqualTo(BORROWER_PHONE);
			ReflectionTestUtils.setField(rental, "borrower", DeletedUserFixture.deletedUser(borrower.getId(), NOW));

			// 거래 상태상 공개 가능한 수락 시점과 완료 직후 모두 번호는 숨긴다.
			assertThat(rentalService.getDetail(1L, 1L).counterpartPhone()).isNull();
			completeRental(rental);
			Clock clock = fixedClockAt(COMPLETED_AT.plusSeconds(1));
			assertThat(newRentalService(clock).getDetail(1L, 1L).counterpartPhone()).isNull();
		}

		@Test
		void 정지된_상대의_번호는_진행_중에_보여준다() {
			// 번호를 가진 대여자를 정지 상태로 두고 수락 건을 조회한다.
			givenAcceptedRental();
			ReflectionTestUtils.setField(borrower, "status", UserStatus.SUSPENDED);
			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			// 진행 중 거래에서 정지 회원의 번호 원문도 제공한다.
			assertThat(detail.counterpartPhone()).isEqualTo(BORROWER_PHONE);
		}

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = "   ")
		void 상대_번호에_내용이_없으면_진행_중이어도_번호를_숨긴다(String phone) {
			// 공개 가능한 거래에서 상대 번호만 null·빈 문자열·공백으로 바꾼다.
			givenAcceptedRental();
			borrower.completeProfile(borrower.getNickname(), phone, BORROWER_PHOTO_KEY);
			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			// 내용 없는 번호는 null로 응답한다.
			assertThat(detail.counterpartPhone()).isNull();
		}

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = "   ")
		void 상대_사진_키에_내용이_없으면_저장소를_호출하지_않는다(String profileImageKey) {
			// 상대 번호는 유지하고 상대 사진 키만 null·빈 문자열·공백으로 바꾼다.
			givenAcceptedRental();
			borrower.completeProfile(borrower.getNickname(), BORROWER_PHONE, profileImageKey);
			RentalDetailResponse detail = rentalService.getDetail(1L, 1L);

			// 번호는 공개하고 사진 URL은 비워 두며 저장소 호출은 생략한다.
			assertThat(detail.counterpartPhone()).isEqualTo(BORROWER_PHONE);
			assertThat(detail.counterpartProfileImageUrl()).isNull();
			verify(imageFileStorage, never()).getUrl(any());
		}

		@Test
		void 당사자가_아니면_볼_수_없다() {
			// 양쪽에 사진 키가 있는 수락 건을 제3자가 조회한다.
			givenAcceptedRental();

			// 권한 오류가 발생하고 저장소에서 사진 URL을 조회하지 않는다.
			assertError(() -> rentalService.getDetail(3L, 1L), RentalErrorCode.RENTAL_ACCESS_DENIED);
			verify(imageFileStorage, never()).getUrl(any());
		}

	}

}
