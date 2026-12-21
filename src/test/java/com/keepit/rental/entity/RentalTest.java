package com.keepit.rental.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.user.entity.User;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

class RentalTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 11, 10, 0);
	private static final RentalPeriod PERIOD =
			new RentalPeriod(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22));

	private User owner;
	private User borrower;
	private Clothing clothing;

	@BeforeEach
	void setUp() {
		owner = user(1L, "주인");
		borrower = user(2L, "대여자");
		clothing = clothing(true);
	}

	private static User user(Long id, String nickname) {
		User user = User.builder().kakaoId("kakao-" + id).nickname(nickname).build();
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private Clothing clothing(boolean deliveryAvailable) {
		return Clothing.builder()
				.owner(owner)
				.title("하객룩 원피스")
				.rentalFee(15000)
				.deliveryAvailable(deliveryAvailable)
				.deliveryFee(deliveryAvailable ? 3500 : null)
				.laundryBy(LaundryBy.BORROWER)
				.laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
	}

	private Rental requested() {
		return Rental.request(clothing, borrower, PERIOD, TradeMethod.DIRECT, NOW);
	}

	private static void assertError(Runnable action, RentalErrorCode expected) {
		assertThatThrownBy(action::run).extracting("responseCode").isEqualTo(expected);
	}

	@Nested
	class 신청 {

		@Test
		void 신청_시점의_조건을_복사하고_48시간_뒤_만료로_잡는다() {
			Rental rental = Rental.request(clothing(true), borrower, PERIOD, TradeMethod.DELIVERY, NOW);

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(rental.getOwner()).isSameAs(owner);
			assertThat(rental.getAppliedRentalFee()).isEqualTo(15000);
			assertThat(rental.getAppliedDeliveryFee()).isEqualTo(3500);
			assertThat(rental.getAppliedLaundryBy()).isEqualTo(LaundryBy.BORROWER);
			assertThat(rental.getAppliedLaundryMethod()).isEqualTo(LaundryMethod.DRY_CLEAN);
			assertThat(rental.getRulesAgreedAt()).isEqualTo(NOW);
			assertThat(rental.getExpiresAt()).isEqualTo(NOW.plusHours(48));
		}

		@Test
		void 직거래면_택배비를_저장하지_않는다() {
			Rental rental = Rental.request(clothing(true), borrower, PERIOD, TradeMethod.DIRECT, NOW);

			assertThat(rental.getAppliedDeliveryFee()).isNull();
		}

		@Test
		void 처음_이력은_대여자가_만든_신청으로_남는다() {
			RentalStatusLog log = requested().createdLog();

			assertThat(log.getFromStatus()).isNull();
			assertThat(log.getToStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(log.getActorType()).isEqualTo(ActorType.BORROWER);
			assertThat(log.getActor()).isSameAs(borrower);
		}

		@Test
		void 내_옷은_빌릴_수_없다() {
			assertError(() -> Rental.request(clothing, owner, PERIOD, TradeMethod.DIRECT, NOW),
					RentalErrorCode.CANNOT_RENT_OWN_CLOTHING);
		}

		@Test
		void 택배_불가_옷은_택배로_신청할_수_없다() {
			assertError(() -> Rental.request(clothing(false), borrower, PERIOD, TradeMethod.DELIVERY, NOW),
					RentalErrorCode.DELIVERY_NOT_AVAILABLE);
		}

		@Test
		void 대여_중지된_옷은_신청할_수_없다() {
			ReflectionTestUtils.setField(clothing, "status", ClothingStatus.PAUSED);

			assertError(() -> requested(), RentalErrorCode.CLOTHING_NOT_RENTABLE);
		}

		@Test
		void 삭제된_옷은_신청할_수_없다() {
			ReflectionTestUtils.setField(clothing, "deletedAt", NOW.minusDays(1));

			assertError(() -> requested(), RentalErrorCode.CLOTHING_NOT_RENTABLE);
		}

	}

	@Nested
	class 수락 {

		@Test
		void 수락하면_상태와_수락_시각이_바뀌고_주인_이력이_남는다() {
			Rental rental = requested();

			RentalStatusLog log = rental.accept(NOW.plusHours(1));

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(rental.getAcceptedAt()).isEqualTo(NOW.plusHours(1));
			assertThat(log.getFromStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(log.getToStatus()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(log.getActorType()).isEqualTo(ActorType.OWNER);
			assertThat(log.getActor()).isSameAs(owner);
		}

		@Test
		void 받는_날이_오늘인_신청은_당일에_수락할_수_있다() {
			RentalPeriod today = new RentalPeriod(NOW.toLocalDate(), NOW.toLocalDate().plusDays(2));
			Rental rental = Rental.request(clothing, borrower, today, TradeMethod.DIRECT, NOW);

			rental.accept(NOW.plusHours(10));

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 받는_날이_지난_신청은_48시간_안이어도_수락할_수_없다() {
			// 오늘 받는 신청을 주인이 다음 날 확인한 경우
			RentalPeriod today = new RentalPeriod(NOW.toLocalDate(), NOW.toLocalDate().plusDays(2));
			Rental rental = Rental.request(clothing, borrower, today, TradeMethod.DIRECT, NOW);

			assertError(() -> rental.accept(NOW.plusDays(1)), RentalErrorCode.RENTAL_START_DATE_PASSED);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@Test
		void 정확히_48시간까지는_수락할_수_있다() {
			Rental rental = requested();

			rental.accept(NOW.plusHours(48));

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 응답_기한_48시간이_지나면_수락할_수_없다() {
			Rental rental = requested();

			assertError(() -> rental.accept(NOW.plusHours(48).plusSeconds(1)),
					RentalErrorCode.RENTAL_REQUEST_EXPIRED);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@Test
		void 이미_처리된_신청은_다시_수락할_수_없다() {
			Rental rental = requested();
			rental.accept(NOW);

			assertError(() -> rental.accept(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
		}

	}

	@Nested
	class 거절 {

		@Test
		void 사유를_골라_거절한다() {
			Rental rental = requested();

			RentalStatusLog log = rental.reject(RejectReason.OWNER_USE, "무시되는 입력");

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.REJECTED);
			assertThat(rental.getRejectReason()).isEqualTo(RejectReason.OWNER_USE);
			assertThat(rental.getRejectReasonDetail()).isNull();
			assertThat(log.getActorType()).isEqualTo(ActorType.OWNER);
		}

		@Test
		void 기타_사유는_직접_입력을_저장한다() {
			Rental rental = requested();

			rental.reject(RejectReason.ETC, "  일정이 바뀌었어요 ");

			assertThat(rental.getRejectReasonDetail()).isEqualTo("일정이 바뀌었어요");
		}

		@Test
		void 사유가_없으면_거절할_수_없다() {
			assertError(() -> requested().reject(null, null), RentalErrorCode.REJECT_REASON_REQUIRED);
		}

		@Test
		void 기타인데_입력이_비어_있으면_거절할_수_없다() {
			assertError(() -> requested().reject(RejectReason.ETC, " "),
					RentalErrorCode.REJECT_REASON_DETAIL_REQUIRED);
		}

	}

	@Nested
	class 취소와_무효 {

		@Test
		void 대여자는_수락_전에_사유_없이_취소할_수_있다() {
			Rental rental = requested();

			RentalStatusLog log = rental.cancel(ActorType.BORROWER, null);

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.CANCELED);
			assertThat(rental.getCanceledBy()).isEqualTo(ActorType.BORROWER);
			assertThat(rental.getCancelReason()).isNull();
			assertThat(log.getActor()).isSameAs(borrower);
			assertThat(log.getReason()).isNull();
		}

		@Test
		void 수락_전에는_주인이_취소할_수_없다() {
			Rental rental = requested();

			assertError(() -> rental.cancel(ActorType.OWNER, "사정이 생겼어요"), RentalErrorCode.RENTAL_ACCESS_DENIED);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		}

		@ParameterizedTest
		@EnumSource(value = ActorType.class, names = {"BORROWER", "OWNER"})
		void 수락_후에는_양쪽_모두_사유를_적어_취소할_수_있다(ActorType actorType) {
			Rental rental = requested();
			rental.accept(NOW);

			RentalStatusLog log = rental.cancel(actorType, "  사정이 생겼어요 ");

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.CANCELED);
			assertThat(rental.getCanceledBy()).isEqualTo(actorType);
			assertThat(rental.getCancelReason()).isEqualTo("사정이 생겼어요");
			assertThat(log.getFromStatus()).isEqualTo(RentalStatus.ACCEPTED);
			assertThat(log.getActor()).isSameAs(actorType == ActorType.OWNER ? owner : borrower);
			assertThat(log.getReason()).isEqualTo("사정이 생겼어요");
		}

		@Test
		void 수락_후_취소는_사유가_없으면_할_수_없다() {
			Rental rental = requested();
			rental.accept(NOW);

			assertError(() -> rental.cancel(ActorType.BORROWER, " "), RentalErrorCode.CANCEL_REASON_REQUIRED);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 옷을_넘긴_뒤에는_취소할_수_없다() {
			Rental rental = requested();
			rental.accept(NOW);
			rental.handOver(NOW);

			assertError(() -> rental.cancel(ActorType.OWNER, "사정이 생겼어요"), RentalErrorCode.INVALID_RENTAL_STATUS);
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.HANDED_OVER);
		}

		@Test
		void 무효_처리는_시스템_이력으로_남는다() {
			Rental rental = requested();

			RentalStatusLog log = rental.invalidate();

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.INVALIDATED);
			assertThat(log.getActorType()).isEqualTo(ActorType.SYSTEM);
			assertThat(log.getActor()).isNull();
			assertThat(log.getReason()).isNotBlank();
		}

		@Test
		void 주인_탈퇴로_신청을_무효화하면_탈퇴_사실을_드러내지_않는_시스템_이력을_남긴다() {
			// 대기 신청을 기간 중복과 구분되는 사유로 종료한다.
			Rental rental = requested();
			RentalStatusLog log = rental.invalidateByUserDelete();

			// 주인이 직접 취소한 거래로 기록하지 않고 시스템이 처리한 무효 이력만 남긴다.
			assertThat(rental.getStatus()).isEqualTo(RentalStatus.INVALIDATED);
			assertThat(rental.getCanceledBy()).isNull();
			assertThat(rental.getCancelReason()).isNull();
			assertThat(log.getRental()).isSameAs(rental);
			assertThat(log.getFromStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(log.getToStatus()).isEqualTo(RentalStatus.INVALIDATED);
			assertThat(log.getActorType()).isEqualTo(ActorType.SYSTEM);
			assertThat(log.getActor()).isNull();
			assertThat(log.getReason()).isEqualTo("대여할 수 없는 옷으로 변경됨");
		}

		@ParameterizedTest(name = "{0} 상태는 주인 탈퇴로 무효화할 수 없다")
		@EnumSource(value = RentalStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "REQUESTED")
		void 대기_신청이_아니면_탈퇴로_무효화할_수_없다(RentalStatus status) {
			// 이미 처리된 신청은 어떤 상태에서도 덮어쓰지 않는다.
			Rental rental = requested();
			ReflectionTestUtils.setField(rental, "status", status);

			assertThatThrownBy(rental::invalidateByUserDelete)
					.isInstanceOf(RentalException.class)
					.extracting("responseCode").isEqualTo(RentalErrorCode.INVALID_RENTAL_STATUS);
			assertThat(rental.getStatus()).isEqualTo(status);
		}

		@Test
		void 만료_처리는_시스템_이력으로_남는다() {
			Rental rental = requested();

			RentalStatusLog log = rental.expire();

			assertThat(rental.getStatus()).isEqualTo(RentalStatus.EXPIRED);
			assertThat(log.getFromStatus()).isEqualTo(RentalStatus.REQUESTED);
			assertThat(log.getActorType()).isEqualTo(ActorType.SYSTEM);
			assertThat(log.getActor()).isNull();
			assertThat(log.getReason()).isNotBlank();
		}

		@Test
		void 이미_처리된_신청은_만료할_수_없다() {
			Rental rental = requested();
			rental.accept(NOW);

			assertError(rental::expire, RentalErrorCode.INVALID_RENTAL_STATUS);
		}

	}

	@Nested
	class 거래_진행 {

		/** 수락까지 끝난 거래 */
		private Rental accepted() {
			Rental rental = requested();
			rental.accept(NOW);
			return rental;
		}

		private Rental completed(LocalDateTime completedAt) {
			// 실제 상태 전이를 거쳐 완료 시각과 연락처 숨김 기한을 기록한다.
			Rental rental = accepted();
			rental.handOver(NOW.plusDays(9));
			rental.receive(NOW.plusDays(9).plusHours(2));
			rental.returnItem(NOW.plusDays(11));
			rental.complete(completedAt);
			return rental;
		}

		@Test
		void 전달_수령_반납_완료_순서로_진행된다() {
			Rental rental = accepted();

			assertThat(rental.handOver(NOW.plusDays(9)).getToStatus()).isEqualTo(RentalStatus.HANDED_OVER);
			assertThat(rental.receive(NOW.plusDays(9).plusHours(2)).getToStatus()).isEqualTo(RentalStatus.RECEIVED);
			assertThat(rental.returnItem(NOW.plusDays(11)).getToStatus()).isEqualTo(RentalStatus.RETURNED);
			assertThat(rental.complete(NOW.plusDays(11).plusHours(3)).getToStatus()).isEqualTo(RentalStatus.COMPLETED);

			assertThat(rental.getHandedOverAt()).isEqualTo(NOW.plusDays(9));
			assertThat(rental.getReceivedAt()).isEqualTo(NOW.plusDays(9).plusHours(2));
			assertThat(rental.getReturnedAt()).isEqualTo(NOW.plusDays(11));
			assertThat(rental.getCompletedAt()).isEqualTo(NOW.plusDays(11).plusHours(3));
		}

		@Test
		void 전달과_완료는_주인_이력으로_수령과_반납은_대여자_이력으로_남는다() {
			Rental rental = accepted();

			assertThat(rental.handOver(NOW).getActor()).isSameAs(owner);
			assertThat(rental.receive(NOW).getActor()).isSameAs(borrower);
			assertThat(rental.returnItem(NOW).getActor()).isSameAs(borrower);
			RentalStatusLog completeLog = rental.complete(NOW);
			assertThat(completeLog.getActor()).isSameAs(owner);
			assertThat(completeLog.getActorType()).isEqualTo(ActorType.OWNER);
		}

		@Test
		void 완료하면_연락처가_7일_뒤_숨겨지도록_기록한다() {
			Rental rental = accepted();
			rental.handOver(NOW);
			rental.receive(NOW);
			rental.returnItem(NOW);

			rental.complete(NOW.plusDays(11));

			assertThat(rental.getPhoneHiddenAt()).isEqualTo(NOW.plusDays(11).plusDays(7));
		}

		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RentalStatus.class, names = {"ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED"})
		@DisplayName("진행 중인 거래는 연락처를 공개한다")
		void 진행_중인_거래는_연락처를_공개한다(RentalStatus status) {
			// 신청 픽스처에 대상 상태를 설정해 상태별 공개 규칙을 검증한다.
			Rental rental = requested();
			ReflectionTestUtils.setField(rental, "status", status);

			// 완료 기한이 없는 진행 중 상태에서도 연락처를 공개한다.
			assertThat(rental.isContactVisible(NOW)).isTrue();
		}

		@ParameterizedTest(name = "{0}")
		@EnumSource(value = RentalStatus.class, names = {"REQUESTED", "REJECTED", "EXPIRED", "INVALIDATED", "CANCELED"})
		@DisplayName("수락 전이거나 완료 없이 종료된 거래는 연락처를 숨긴다")
		void 수락_전이거나_완료_없이_종료된_거래는_연락처를_숨긴다(RentalStatus status) {
			// 신청 픽스처에 만료를 포함한 비공개 대상 상태를 각각 설정한다.
			Rental rental = requested();
			ReflectionTestUtils.setField(rental, "status", status);

			// 각 상태에서 연락처가 숨겨지는지 확인한다.
			assertThat(rental.isContactVisible(NOW)).isFalse();
		}

		@Test
		@DisplayName("완료한 거래는 완료 7일 뒤 숨김 기한에 도달하면 연락처를 숨긴다")
		void 완료한_거래는_숨김_기한_전까지만_연락처를_공개한다() {
			// 완료 시각을 고정하고 명세의 7일을 더해 기대 기한을 구한다.
			LocalDateTime completedAt = NOW.plusDays(11).plusHours(3);
			Rental rental = completed(completedAt);
			LocalDateTime expectedPhoneHiddenAt = completedAt.plusDays(7);

			// 저장된 기한과 기한 1초 전·정각·1초 뒤의 공개 여부를 확인한다.
			assertThat(rental.getPhoneHiddenAt()).isEqualTo(expectedPhoneHiddenAt);
			assertThat(rental.isContactVisible(expectedPhoneHiddenAt.minusSeconds(1))).isTrue();
			assertThat(rental.isContactVisible(expectedPhoneHiddenAt)).isFalse();
			assertThat(rental.isContactVisible(expectedPhoneHiddenAt.plusSeconds(1))).isFalse();
		}

		@Test
		@DisplayName("완료한 거래에 숨김 기한이 없으면 연락처를 숨긴다")
		void 완료한_거래에_숨김_기한이_없으면_연락처를_숨긴다() {
			// 완료 시각은 남기고 저장된 숨김 기한만 비운다.
			LocalDateTime completedAt = NOW.plusDays(11).plusHours(3);
			Rental rental = completed(completedAt);
			ReflectionTestUtils.setField(rental, "phoneHiddenAt", null);

			// 보통 공개되는 완료 직후에도 저장된 기한이 없으면 숨긴다.
			assertThat(rental.isContactVisible(completedAt.plusSeconds(1))).isFalse();
		}

		@Test
		void 단계를_건너뛸_수_없다() {
			Rental justAccepted = accepted();

			assertError(() -> justAccepted.receive(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
			assertError(() -> justAccepted.returnItem(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
			assertError(() -> justAccepted.complete(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
			assertThat(justAccepted.getStatus()).isEqualTo(RentalStatus.ACCEPTED);
		}

		@Test
		void 수락_전에는_전달할_수_없다() {
			assertError(() -> requested().handOver(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
		}

		@Test
		void 같은_단계를_두_번_할_수_없다() {
			Rental rental = accepted();
			rental.handOver(NOW);

			assertError(() -> rental.handOver(NOW), RentalErrorCode.INVALID_RENTAL_STATUS);
		}

	}

	@Nested
	class 다음_할_일 {

		@Test
		void 상태마다_다음에_할_일과_주체를_알려준다() {
			Rental rental = requested();
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.WAIT_RESPONSE);

			rental.accept(NOW);
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.HANDOVER);
			assertThat(rental.nextAction().getActorType()).isEqualTo(ActorType.OWNER);

			rental.handOver(NOW);
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.RECEIVE);
			assertThat(rental.nextAction().getActorType()).isEqualTo(ActorType.BORROWER);

			rental.receive(NOW);
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.RETURN);

			rental.returnItem(NOW);
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.COMPLETE);

			rental.complete(NOW);
			assertThat(rental.nextAction()).isEqualTo(RentalNextAction.NONE);
			assertThat(rental.nextAction().getActorType()).isNull();
		}

		@Test
		void 끝난_거래는_할_일이_없다() {
			Rental rejected = requested();
			rejected.reject(RejectReason.TOO_FAR, null);

			assertThat(rejected.nextAction()).isEqualTo(RentalNextAction.NONE);
		}

	}

	@Test
	void 주인과_대여자를_id로_구분한다() {
		Rental rental = requested();

		assertThat(rental.isOwnedBy(1L)).isTrue();
		assertThat(rental.isBorrowedBy(2L)).isTrue();
		assertThat(rental.isOwnedBy(2L)).isFalse();
		assertThat(rental.isBorrowedBy(3L)).isFalse();
	}

}
