package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.exception.BaseException;
import com.keepit.notification.service.NotificationService;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.report.entity.ReportStatus;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 회원 탈퇴 트랜잭션 안에서 하는 거래·신고 조회와 신청 종료를 실제 MySQL에서 확인한다. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, UserRentalCleanupService.class})
@ActiveProfiles("test")
class UserRentalCleanupServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 20, 12, 0);

	@Autowired private TestEntityManager em;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private UserRentalCleanupService service;
	@MockitoBean private NotificationService notificationService;

	private User owner;
	private User borrower;
	private User other;

	@BeforeEach
	void setUp() {
		// 거래 양쪽과 거래에 참여하지 않은 제삼자를 구분한다.
		owner = member("주인");
		borrower = member("대여자");
		other = member("다른회원");
	}

	@ParameterizedTest(name = "{0}의 {1} 거래")
	@CsvSource({
			"OWNER, ACCEPTED", "OWNER, HANDED_OVER", "OWNER, RECEIVED", "OWNER, RETURNED",
			"BORROWER, ACCEPTED", "BORROWER, HANDED_OVER", "BORROWER, RECEIVED", "BORROWER, RETURNED"
	})
	@DisplayName("수락부터 반납 확인 전까지는 양쪽 모두 USER_409_1로 탈퇴를 거절한다")
	void blocksBothParticipantsDuringRental(ActorType role, RentalStatus status) {
		// 진행 중인 거래 한 건이 주인과 대여자의 탈퇴를 모두 막는지 확인한다.
		rental(owner, borrower, status);
		flushAndClear();

		assertBlocked(participant(role), "USER_409_1");
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RentalStatus.class, names = {
			"REQUESTED", "COMPLETED", "REJECTED", "EXPIRED", "INVALIDATED", "CANCELED"
	})
	@DisplayName("대기 중이거나 이미 끝난 거래는 양쪽 모두 탈퇴를 막지 않는다")
	void allowsBothParticipantsOutsideActiveRental(RentalStatus status) {
		Rental existing = rental(owner, borrower, status);
		flushAndClear();
		Snapshot before = snapshot(existing);

		// 차단 여부만 확인하는 단계에서는 정상적인 대기 신청도 종료하지 않는다.
		assertThatCode(() -> service.validateUserDeletion(owner.getId())).doesNotThrowAnyException();
		assertThatCode(() -> service.validateUserDeletion(borrower.getId())).doesNotThrowAnyException();
		flushAndClear();
		assertThat(snapshot(existing)).isEqualTo(before);
	}

	@ParameterizedTest(name = "신고 {0}, 신고자 {1}, 탈퇴 신청자 {2}")
	@CsvSource({
			"RECEIVED, OWNER, OWNER", "RECEIVED, OWNER, BORROWER",
			"RECEIVED, BORROWER, OWNER", "RECEIVED, BORROWER, BORROWER",
			"REVIEWING, OWNER, OWNER", "REVIEWING, OWNER, BORROWER",
			"REVIEWING, BORROWER, OWNER", "REVIEWING, BORROWER, BORROWER"
	})
	@DisplayName("처리 중인 신고가 있으면 신고자와 상대방 모두 USER_409_2로 탈퇴를 거절한다")
	void blocksBothSidesOfOpenReport(ReportStatus status, ActorType reporter, ActorType applicant) {
		// 진행 중 거래 차단과 섞이지 않도록 완료된 거래에 신고를 넣는다.
		Rental completed = rental(owner, borrower, RentalStatus.COMPLETED);
		report(completed, participant(reporter), status);
		flushAndClear();

		assertBlocked(participant(applicant), "USER_409_2");
	}

	@ParameterizedTest(name = "다른 회원끼리의 신고 {0}")
	@EnumSource(value = ReportStatus.class, names = {"RECEIVED", "REVIEWING"})
	@DisplayName("해결된 신고와 다른 회원끼리의 진행 중 거래·처리 중 신고는 탈퇴를 막지 않는다")
	void ignoresResolvedAndUnrelatedCases(ReportStatus status) {
		// 같은 상대가 다른 회원과 진행 중인 거래나 신고가 있어도 내 거래에 한해서만 판단한다.
		report(rental(owner, borrower, RentalStatus.COMPLETED), borrower, ReportStatus.RESOLVED);
		report(rental(borrower, other, RentalStatus.COMPLETED), other, status);
		rental(other, borrower, RentalStatus.ACCEPTED);
		flushAndClear();

		assertThatCode(() -> service.validateUserDeletion(owner.getId())).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("진행 중 거래와 처리 중 신고가 모두 있으면 신청을 바꾸지 않고 USER_409_1을 먼저 반환한다")
	void prioritizesRentalAndLeavesPendingRequestsUntouched() {
		// 진행 중인 거래와 신고가 걸린 거래에서 탈퇴 회원의 역할을 다르게 둔다.
		rental(borrower, owner, RentalStatus.RETURNED);
		report(rental(owner, other, RentalStatus.COMPLETED), other, ReportStatus.REVIEWING);
		Rental pending = request(owner, borrower, NOW);
		flushAndClear();
		Snapshot before = snapshot(pending);

		// 거절 시점에는 대기 신청이나 기존 이력에 변경이 없어야 한다.
		assertBlocked(owner, "USER_409_1");
		flushAndClear();
		assertThat(snapshot(pending)).isEqualTo(before);
	}

	@Test
	@DisplayName("낸 신청은 대여자가 취소하고 받은 신청은 시스템이 무효화하며 종료 이력을 한 번씩만 남긴다")
	void closesPendingRequestsByRoleIncludingExactDeadline() {
		// 양쪽에 일반 대기 건과 응답 기한 정각인 건을 함께 두어 한 건만 처리하는 오류도 확인한다.
		List<Rental> outgoing = List.of(request(borrower, owner, NOW), request(other, owner, NOW.minusHours(48)));
		List<Rental> incoming = List.of(request(owner, borrower, NOW), request(owner, other, NOW.minusHours(48)));
		flushAndClear();

		// 첫 실행 결과를 DB에서 확인한 뒤 같은 요청을 반복해도 이력을 덧붙이지 않아야 한다.
		service.closePendingRequests(owner.getId(), NOW);
		flushAndClear();
		outgoing.forEach(this::assertCanceledByBorrower);
		incoming.forEach(this::assertInvalidatedBySystem);
		service.closePendingRequests(owner.getId(), NOW);
		flushAndClear();
		outgoing.forEach(this::assertCanceledByBorrower);
		incoming.forEach(this::assertInvalidatedBySystem);
	}

	@Test
	@DisplayName("기한을 넘긴 양쪽 신청은 자동 만료 배치에 맡기고 다른 회원끼리의 대기 신청도 보존한다")
	void preservesOverdueAndUnrelatedRequests() {
		// DATETIME(6)에서 48시간을 1마이크로초라도 넘기면 만료 배치의 대상이다.
		LocalDateTime overdue = NOW.minusHours(48).minusNanos(1_000);
		Rental outgoing = request(borrower, owner, overdue);
		Rental incoming = request(owner, other, overdue);
		Rental unrelated = request(borrower, other, NOW);
		Rental pending = request(owner, borrower, NOW);
		flushAndClear();
		Snapshot outgoingBefore = snapshot(outgoing);
		Snapshot incomingBefore = snapshot(incoming);
		Snapshot unrelatedBefore = snapshot(unrelated);

		// 실제 종료할 신청을 함께 두어 전체를 건너뛰는 구현이 통과하지 않게 한다.
		service.closePendingRequests(owner.getId(), NOW);
		flushAndClear();
		assertInvalidatedBySystem(pending);
		assertThat(snapshot(outgoing)).isEqualTo(outgoingBefore);
		assertThat(snapshot(incoming)).isEqualTo(incomingBefore);
		assertThat(snapshot(unrelated)).isEqualTo(unrelatedBefore);
	}

	@ParameterizedTest(name = "{0} 거래와 기존 상태 이력")
	@EnumSource(value = RentalStatus.class, names = {"COMPLETED", "REJECTED", "EXPIRED", "INVALIDATED", "CANCELED"})
	@DisplayName("이미 끝난 거래는 주인과 대여자 어느 쪽이 탈퇴해도 행과 전체 이력을 보존한다")
	void preservesFinishedRentalsAndTheirHistory(RentalStatus status) {
		// 빌린 거래와 빌려준 거래의 종료 상태와 이력을 대기 신청 정리 전후로 비교한다.
		Rental lent = rental(owner, borrower, status);
		Rental borrowed = rental(other, owner, status);
		flushAndClear();
		Snapshot lentBefore = snapshot(lent);
		Snapshot borrowedBefore = snapshot(borrowed);

		service.closePendingRequests(owner.getId(), NOW);
		flushAndClear();
		assertThat(snapshot(lent)).isEqualTo(lentBefore);
		assertThat(snapshot(borrowed)).isEqualTo(borrowedBefore);
	}

	private void assertBlocked(User applicant, String expectedCode) {
		// 애플리케이션 예외와 외부에 전달될 HTTP 상태 및 오류 코드를 함께 확인한다.
		assertThatExceptionOfType(BaseException.class)
				.isThrownBy(() -> service.validateUserDeletion(applicant.getId()))
				.satisfies(error -> {
					assertThat(error.getResponseCode().getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(error.getResponseCode().getCode()).isEqualTo(expectedCode);
				});
	}

	private void assertCanceledByBorrower(Rental original) {
		// 수락 전 취소는 사유 없이 탈퇴 회원 본인을 행위자로 남긴다.
		Rental saved = em.find(Rental.class, original.getId());
		assertThat(saved.getStatus()).isEqualTo(RentalStatus.CANCELED);
		assertThat(saved.getCanceledBy()).isEqualTo(ActorType.BORROWER);
		assertThat(saved.getCancelReason()).isNull();
		assertThat(history(saved)).containsExactly(
				tuple(null, "REQUESTED", "BORROWER", owner.getId(), null),
				tuple("REQUESTED", "CANCELED", "BORROWER", owner.getId(), null));
	}

	private void assertInvalidatedBySystem(Rental original) {
		// 주인이 받은 신청은 상대방에게 탈퇴 사실을 노출하지 않는 고정 사유로 무효화한다.
		Rental saved = em.find(Rental.class, original.getId());
		assertThat(saved.getStatus()).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(saved.getCanceledBy()).isNull();
		assertThat(saved.getCancelReason()).isNull();
		assertThat(history(saved)).containsExactly(
				tuple(null, "REQUESTED", "BORROWER", original.getBorrower().getId(), null),
				tuple("REQUESTED", "INVALIDATED", "SYSTEM", null, "대여할 수 없는 옷으로 변경됨"));
	}

	private List<Tuple> history(Rental rental) {
		// 연관 객체의 동일성 대신 DB에 실제로 남은 actor_id와 사유를 읽는다.
		return jdbc.query("""
				SELECT from_status, to_status, actor_type, actor_id, reason
				FROM rental_status_logs WHERE rental_id = ? ORDER BY id
				""", (row, index) -> tuple(row.getString("from_status"), row.getString("to_status"),
				row.getString("actor_type"), row.getObject("actor_id", Long.class), row.getString("reason")), rental.getId());
	}

	private record Snapshot(Map<String, Object> rental, List<Map<String, Object>> logs) {
	}

	private Snapshot snapshot(Rental rental) {
		// 보존 대상은 상태뿐 아니라 기존 시각·사유·이력 ID까지 그대로인지 비교한다.
		return new Snapshot(jdbc.queryForMap("SELECT * FROM rentals WHERE id = ?", rental.getId()),
				jdbc.queryForList("SELECT * FROM rental_status_logs WHERE rental_id = ? ORDER BY id", rental.getId()));
	}

	private User participant(ActorType role) {
		return role == ActorType.OWNER ? owner : borrower;
	}

	private User member(String nickname) {
		return em.persist(User.builder().kakaoId("cleanup-" + nickname).nickname(nickname).phone("01012345678").build());
	}

	private Rental request(User lender, User applicant, LocalDateTime requestedAt) {
		// 각 거래에 별도 옷을 만들어 다른 신청과 기간이 겹쳐도 독립적으로 상태를 준비한다.
		Clothing clothing = em.persist(Clothing.builder().owner(lender).region(em.find(Region.class, 14))
				.title("셔츠").category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN).build());
		var start = requestedAt.toLocalDate().plusDays(3);
		Rental rental = em.persist(Rental.request(clothing, applicant, new RentalPeriod(start, start.plusDays(2)),
				TradeMethod.DIRECT, requestedAt));
		em.persist(rental.createdLog());
		return rental;
	}

	private Rental rental(User lender, User applicant, RentalStatus status) {
		// 기한이 아직 남은 취소·거절·무효 건도 준비해 시각만으로 대기 신청을 고르는 오류를 잡는다.
		LocalDateTime requestedAt = switch (status) {
			case REQUESTED, CANCELED, REJECTED, INVALIDATED -> NOW.minusHours(1);
			default -> NOW.minusDays(7);
		};
		Rental rental = request(lender, applicant, requestedAt);

		// 수락 전 종료된 신청은 각각의 원래 사유와 행위자가 남도록 실제 전이를 사용한다.
		switch (status) {
			case REQUESTED -> { }
			case CANCELED -> em.persist(rental.cancel(ActorType.BORROWER, null));
			case REJECTED -> em.persist(rental.reject(RejectReason.OWNER_USE, null));
			case EXPIRED -> em.persist(rental.expire());
			case INVALIDATED -> em.persist(rental.invalidate());
			default -> progressRental(rental, status);
		}
		return rental;
	}

	private void progressRental(Rental rental, RentalStatus status) {
		// 진행 중 거래와 완료 거래에 실제 단계별 시각과 상태 이력을 채운다.
		em.persist(rental.accept(NOW.minusDays(6)));
		if (status == RentalStatus.ACCEPTED) {
			return;
		}
		em.persist(rental.handOver(NOW.minusDays(4)));
		if (status == RentalStatus.HANDED_OVER) {
			return;
		}
		em.persist(rental.receive(NOW.minusDays(4).plusHours(1)));
		if (status == RentalStatus.RECEIVED) {
			return;
		}
		em.persist(rental.returnItem(NOW.minusDays(2)));
		if (status == RentalStatus.RETURNED) {
			return;
		}
		em.persist(rental.complete(NOW.minusDays(1)));
	}

	private void report(Rental rental, User reporter, ReportStatus status) {
		// 신고 접수 기능과 별개로 탈퇴 검증에 필요한 신고 상태만 직접 저장한다.
		em.flush();
		jdbc.update("""
				INSERT INTO reports (rental_id, reporter_id, type, content, status, resolved_at, created_at, updated_at)
				VALUES (?, ?, 'ETC', '거래 확인 요청', ?, ?, ?, ?)
				""", rental.getId(), reporter.getId(), status.name(), status == ReportStatus.RESOLVED ? NOW : null, NOW, NOW);
	}

	private void flushAndClear() {
		em.flush();
		em.clear();
	}
}
