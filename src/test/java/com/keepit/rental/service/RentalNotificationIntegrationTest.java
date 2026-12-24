package com.keepit.rental.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.keepit.TestcontainersConfiguration;
import com.keepit.support.MySqlRootJdbc;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.exception.BaseException;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.push.RecordingPushSender;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.exception.UserErrorCode;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import com.keepit.user.service.UserDeleteService;
import jakarta.persistence.EntityManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

@SpringBootTest(properties = "firebase.service-account-file=")
@Import({TestcontainersConfiguration.class, RentalNotificationIntegrationTest.TestConfig.class})
@ActiveProfiles("test")
class RentalNotificationIntegrationTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 24, 12, 0);
	private static final LocalDate START = NOW.toLocalDate().plusDays(3);
	private static final LocalDate END = START.plusDays(2);
	private static final int TIMEOUT = 15;

	@Autowired private RentalService rentalService;
	@Autowired private RentalExpiryService rentalExpiryService;
	@Autowired private UserDeleteService userDeleteService;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private RefreshTokenRepository sessions;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JdbcConnectionDetails connectionDetails;
	@Autowired private EntityManager entityManager;
	@Autowired private PlatformTransactionManager transactionManager;
	@Autowired private RecordingPushSender sender;
	@MockitoBean private KakaoOAuthClient kakao;
	@MockitoSpyBean private RentalRepository rentals;
	@MockitoSpyBean private RentalSupportRepository supportRepository;
	@MockitoSpyBean private NotificationService notificationService;
	@MockitoSpyBean(name = "pushDeliveryExecutor") private ThreadPoolTaskExecutor pushExecutor;

	private final List<Long> memberIds = new ArrayList<>();
	private final List<Long> clothingIds = new ArrayList<>();
	private User owner;
	private User borrower;
	private long clothingId;

	@BeforeEach
	void setUp() {
		// 실행 큐에 맡긴 첫 발송은 보류해 실제 커밋된 작업을 발송 성공으로 삭제되기 전에 확인한다.
		sender.reset();
		doNothing().when(pushExecutor).execute(any(Runnable.class));

		// 상태 전환의 기존 검증을 통과할 수 있도록 프로필이 완료된 두 회원과 옷을 준비한다.
		owner = member(881001L, "알림옷주인");
		borrower = member(881002L, "알림대여자");
		clothingId = clothing(owner);
	}

	@AfterEach
	void cleanUp() {
		// 알림과 기기의 작업은 FK로 정리하고, 대여·옷·회원은 참조하는 행부터 삭제한다.
		for (Long id : clothingIds) {
			jdbc.update("DELETE FROM notifications WHERE rental_id IN (SELECT id FROM rentals WHERE clothing_id = ?)", id);
			jdbc.update("DELETE FROM rental_photos WHERE rental_id IN (SELECT id FROM rentals WHERE clothing_id = ?)", id);
			jdbc.update("DELETE FROM rental_status_logs WHERE rental_id IN (SELECT id FROM rentals WHERE clothing_id = ?)", id);
			jdbc.update("DELETE FROM rentals WHERE clothing_id = ?", id);
			jdbc.update("DELETE FROM clothes WHERE id = ?", id);
		}
		for (Long id : memberIds) {
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", id);
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", id);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", id);
			jdbc.update("DELETE FROM users WHERE id = ?", id);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	@DisplayName("신청은 옷 주인에게 알림 한 건을 저장하고 주인의 등록 기기마다 작업을 만든다")
	void requestNotifiesOwnerAndCreatesTasksOnlyForOwnersDevices(boolean ownerHasDevices) {
		// 신청자에게도 기기를 둬도 신청 알림 대상은 옷 주인이다.
		device(borrower, "request-borrower");
		List<Long> deviceIds = ownerHasDevices
				? List.of(device(owner, "request-owner-first"), device(owner, "request-owner-second"))
				: List.of();

		// 실제 신청이 커밋되면 새 대여 ID에 연결된 알림과 기기별 작업을 확인한다.
		Long rentalId = rentalService.request(borrower.getId(), clothingId, new RentalPeriod(START, END),
				TradeMethod.DIRECT, true);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.REQUESTED);
		var notice = new Notice(owner.getId(), NotificationType.REQUEST_ARRIVED, rentalId);
		assertThat(notices()).containsExactly(notice);
		assertThat(tasks()).containsExactlyInAnyOrderElementsOf(deviceIds.stream()
				.map(deviceId -> new DeliveryTask(notice, deviceId)).toList());
	}

	@Test
	@DisplayName("수락과 겹친 신청의 무효 알림은 각각 해당 대여자와 자기 신청 ID로 저장된다")
	void acceptanceNotifiesWinnerAndEachInvalidatedApplicant() {
		// 같은 옷에 겹치는 신청 둘과 겹치지 않는 신청 하나를 따로 준비한다.
		User firstRival = member(881003L, "알림경합첫회원");
		User secondRival = member(881004L, "알림경합둘회원");
		User unrelated = member(881005L, "알림다른신청");
		long accepted = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long invalidatedFirst = rental(clothingId, owner, firstRival, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long invalidatedSecond = rental(clothingId, owner, secondRival, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long unchanged = rental(clothingId, owner, unrelated, RentalStatus.REQUESTED, NOW.plusHours(12), START.plusDays(10));
		long acceptedDevice = device(borrower, "accept-winner");
		long firstRivalDevice = device(firstRival, "accept-rival-first");
		long secondRivalDevice = device(secondRival, "accept-rival-second");
		device(owner, "accept-owner");
		device(unrelated, "accept-unrelated");

		// 수락한 신청 ID를 다른 대여자의 무효 알림에 잘못 재사용하지 않는지 확인한다.
		rentalService.accept(owner.getId(), accepted);
		assertThat(rentalStatus(accepted)).isEqualTo(RentalStatus.ACCEPTED);
		assertThat(rentalStatus(invalidatedFirst)).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(rentalStatus(invalidatedSecond)).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(rentalStatus(unchanged)).isEqualTo(RentalStatus.REQUESTED);
		assertSignals(
				signal(borrower, NotificationType.ACCEPTED, accepted, acceptedDevice),
				signal(firstRival, NotificationType.INVALIDATED, invalidatedFirst, firstRivalDevice),
				signal(secondRival, NotificationType.INVALIDATED, invalidatedSecond, secondRivalDevice));
	}

	@Test
	@DisplayName("두 옷에서 서로 다른 대여자를 동시에 수락해도 교착 없이 각 대여자에게 무효 알림이 한 건씩 저장된다")
	void concurrentAcceptancesWithCrossedBorrowersNotifyInvalidatedApplicantsWithoutDeadlock() throws Exception {
		// 같은 두 대여자가 두 옷에 같은 기간으로 신청하고, 옷마다 다른 대여자가 수락된다.
		User secondOwner = member(881003L, "알림둘째주인");
		User secondBorrower = member(881004L, "알림둘째대여자");
		long secondClothingId = clothing(secondOwner);
		LocalDateTime expiresAt = NOW.plusHours(12);
		long firstAccepted = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, expiresAt, START);
		long firstInvalidated = rental(clothingId, owner, secondBorrower, RentalStatus.REQUESTED, expiresAt, START);
		long secondAccepted = rental(secondClothingId, secondOwner, secondBorrower, RentalStatus.REQUESTED, expiresAt, START);
		long secondInvalidated = rental(secondClothingId, secondOwner, borrower, RentalStatus.REQUESTED, expiresAt, START);

		// notifyRental은 기존 트랜잭션이 필요하므로 스파이도 트랜잭션 안에서 설정한다.
		var beforeInvalidation = new CountDownLatch(2);
		readCommitted().executeWithoutResult(status -> doAnswer(invocation -> {
			// 상대가 잠근 대여자 행을 알림 FK로 참조하기 직전에 두 수락을 맞춘다.
			// 회원 잠금에서 이미 직렬화된 경우에는 5초 뒤 먼저 도착한 쪽이 저장하고 커밋한다.
			beforeInvalidation.countDown();
			beforeInvalidation.await(5, SECONDS);
			return invocation.callRealMethod();
		}).when(notificationService).notifyRental(any(), any(), eq(NotificationType.INVALIDATED)));

		// 별도 트랜잭션에서 두 수락을 실행하고, 어느 한쪽이라도 롤백되면 예외를 테스트에 전달한다.
		var workers = Executors.newFixedThreadPool(2);
		try {
			var results = workers.invokeAll(List.of(
					() -> rentalService.accept(owner.getId(), firstAccepted),
					() -> rentalService.accept(secondOwner.getId(), secondAccepted)), TIMEOUT, SECONDS);
			for (var result : results) {
				result.get();
			}
		} finally {
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}

		// 두 수락이 커밋된 뒤 각 옷에서 겹친 신청만 무효가 되었는지 확인한다.
		assertThat(rentalStatus(firstAccepted)).isEqualTo(RentalStatus.ACCEPTED);
		assertThat(rentalStatus(secondAccepted)).isEqualTo(RentalStatus.ACCEPTED);
		assertThat(rentalStatus(firstInvalidated)).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(rentalStatus(secondInvalidated)).isEqualTo(RentalStatus.INVALIDATED);

		// 각 대여자는 자신이 수락되지 않은 옷의 신청 ID로 무효 알림을 한 건씩 받는다.
		assertThat(notices()).filteredOn(notice -> notice.type() == NotificationType.INVALIDATED)
				.containsExactlyInAnyOrder(
						new Notice(secondBorrower.getId(), NotificationType.INVALIDATED, firstInvalidated),
						new Notice(borrower.getId(), NotificationType.INVALIDATED, secondInvalidated));
	}

	@Test
	@DisplayName("다른 옷의 수락으로 주인과 신청자의 신청이 무효가 돼도 새 신청과 수락은 교착 없이 성공한다")
	void concurrentRequestAndAcceptanceInvalidatingBothApplicantsCompleteWithoutDeadlock() throws Exception {
		// 회원 ID 순으로 수락이 C를 먼저 잠그도록 두 번째 옷의 주인 C와 신청자 D를 차례로 저장한다.
		User secondOwner = member(881003L, "알림둘째주인");
		User applicant = member(881004L, "알림새신청자");
		assertThat(secondOwner.getId()).isLessThan(applicant.getId());
		long secondClothingId = clothing(secondOwner);

		// 첫 번째 옷에서 B를 수락하면 C와 D의 신청이 모두 무효가 된다.
		LocalDateTime expiresAt = NOW.plusHours(12);
		long accepted = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, expiresAt, START);
		long ownerRequest = rental(clothingId, owner, secondOwner, RentalStatus.REQUESTED, expiresAt, START);
		long applicantRequest = rental(clothingId, owner, applicant, RentalStatus.REQUESTED, expiresAt, START);

		// D가 회원 잠금을 얻은 뒤 새 신청을 저장하기 전까지 일정 검증 단계에서 기다리게 한다.
		var applicantLocked = new CountDownLatch(1);
		var resumeRequest = new CountDownLatch(1);
		doAnswer(invocation -> {
			applicantLocked.countDown();
			awaitSignal(resumeRequest);
			return invocation.callRealMethod();
		}).when(supportRepository).findUnavailablePeriods(secondClothingId);

		var workers = Executors.newFixedThreadPool(2);
		long newRequest;
		try {
			// 두 번째 옷 신청이 D의 잠금을 보유한 상태에서 첫 번째 옷 수락을 시작한다.
			var request = workers.submit(() -> rentalService.request(applicant.getId(), secondClothingId,
					new RentalPeriod(START, END), TradeMethod.DIRECT, true));
			assertThat(applicantLocked.await(TIMEOUT, SECONDS)).as("신청자 잠금 후 일정 검증 진입").isTrue();
			var acceptance = workers.submit(() -> rentalService.accept(owner.getId(), accepted));

			// 신청이 D만 잠그면 수락은 C를 잠근 채 D에서, 둘 다 잠그면 C에서 기다린다.
			await().atMost(TIMEOUT, SECONDS).until(() -> isWaitingForUserLock(secondOwner.getId(), applicant.getId()));
			resumeRequest.countDown();
			newRequest = request.get(TIMEOUT, SECONDS);
			acceptance.get(TIMEOUT, SECONDS);
		} finally {
			resumeRequest.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}

		// 첫 번째 옷의 수락·무효 처리와 두 번째 옷에 대한 D의 새 신청이 모두 커밋돼야 한다.
		assertThat(rentalStatus(accepted)).isEqualTo(RentalStatus.ACCEPTED);
		assertThat(rentalStatus(ownerRequest)).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(rentalStatus(applicantRequest)).isEqualTo(RentalStatus.INVALIDATED);
		assertThat(jdbc.queryForList("""
				SELECT id FROM rentals WHERE clothing_id = ? AND borrower_id = ? AND status = 'REQUESTED'
				""", Long.class, secondClothingId, applicant.getId())).containsExactly(newRequest);

		// C에게는 자기 신청의 무효 알림과 자기 옷에 들어온 새 신청 알림이 각각 한 건씩 남는다.
		assertThat(notices()).containsExactlyInAnyOrder(
				new Notice(borrower.getId(), NotificationType.ACCEPTED, accepted),
				new Notice(secondOwner.getId(), NotificationType.INVALIDATED, ownerRequest),
				new Notice(applicant.getId(), NotificationType.INVALIDATED, applicantRequest),
				new Notice(secondOwner.getId(), NotificationType.REQUEST_ARRIVED, newRequest));
	}

	@Test
	@DisplayName("거절하면 대여자에게 거절 알림과 해당 기기 작업을 만든다")
	void rejectionNotifiesBorrower() {
		long rentalId = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long borrowerDevice = device(borrower, "reject-borrower");
		device(owner, "reject-owner");

		// 거절한 회원 대신 신청한 대여자에게만 알림과 발송 작업이 저장돼야 한다.
		rentalService.reject(owner.getId(), rentalId, RejectReason.OWNER_USE, null);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.REJECTED);
		assertSignals(signal(borrower, NotificationType.REJECTED, rentalId, borrowerDevice));
	}

	@ParameterizedTest(name = "{0} 상태에서 옷 주인 취소={1}")
	@CsvSource({"REQUESTED, false", "ACCEPTED, true", "ACCEPTED, false"})
	@DisplayName("수락 전후에 취소하면 상태와 행위자에 맞는 상대방에게만 알린다")
	void cancellationNotifiesTheOtherParticipant(RentalStatus previousStatus, boolean ownerCancels) {
		long rentalId = rental(clothingId, owner, borrower, previousStatus, NOW.plusHours(12), START);
		long ownerDevice = device(owner, "cancel-owner");
		long borrowerDevice = device(borrower, "cancel-borrower");

		// 수락 전에는 대여자만, 수락 후에는 양쪽 모두 취소할 수 있다.
		rentalService.cancel(ownerCancels ? owner.getId() : borrower.getId(), rentalId,
				previousStatus == RentalStatus.REQUESTED ? null : "거래 일정 변경");
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.CANCELED);
		assertSignals(signal(ownerCancels ? borrower : owner, NotificationType.CANCELED, rentalId,
				ownerCancels ? borrowerDevice : ownerDevice));
	}

	@Test
	@DisplayName("권한이나 상태 검증에서 실패하면 알림과 작업을 만들지 않는다")
	void validationFailuresLeaveNoNotification() {
		long requested = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long canceled = rental(clothingId, owner, borrower, RentalStatus.CANCELED, NOW.plusHours(12), START);
		device(owner, "invalid-owner");
		device(borrower, "invalid-borrower");

		// 각각 권한과 상태에서 막히는 요청이 상태·알림·작업을 건드리지 않는지 확인한다.
		assertRentalError(() -> rentalService.accept(borrower.getId(), requested), RentalErrorCode.RENTAL_ACCESS_DENIED);
		assertRentalError(() -> rentalService.reject(owner.getId(), canceled, RejectReason.OWNER_USE, null),
				RentalErrorCode.INVALID_RENTAL_STATUS);
		assertThat(rentalStatus(requested)).isEqualTo(RentalStatus.REQUESTED);
		assertThat(rentalStatus(canceled)).isEqualTo(RentalStatus.CANCELED);
		assertSignals();
	}

	@Test
	@DisplayName("대여 수락이 롤백되면 수락 알림과 작업도 사라지고 첫 발송이 예약되지 않는다")
	void rentalRollbackAlsoRollsBackNotificationAndTask() {
		long rentalId = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long deviceId = device(borrower, "rollback-borrower");

		// 실제 수락 호출 직후에는 같은 트랜잭션에서 상태와 알림, 작업이 모두 보여야 한다.
		readCommitted().executeWithoutResult(status -> {
			rentalService.accept(owner.getId(), rentalId);
			entityManager.flush();
			assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.ACCEPTED);
			assertSignals(signal(borrower, NotificationType.ACCEPTED, rentalId, deviceId));
			status.setRollbackOnly();
		});

		// 롤백 후에는 상태가 원복되고 발송 큐에 작업이 제출되지 않는다.
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.REQUESTED);
		assertSignals();
		verify(pushExecutor, never()).execute(any(Runnable.class));
	}

	@Test
	@DisplayName("전달·수령·반납·완료는 상태만 바꾸고 푸시 알림을 만들지 않는다")
	void handoffAndLaterStepsDoNotNotify() {
		long rentalId = rental(clothingId, owner, borrower, RentalStatus.ACCEPTED, NOW.plusHours(12), START);
		device(owner, "checkpoint-owner");
		device(borrower, "checkpoint-borrower");
		checkpointPhotos(rentalId, owner, "HANDOVER");
		checkpointPhotos(rentalId, borrower, "RECEIVE");
		checkpointPhotos(rentalId, borrower, "RETURN");

		// 단계별 필수 사진으로 실제 상태 전이를 성공시키고 매 단계에 새 알림이 없는지 확인한다.
		rentalService.handOver(owner.getId(), rentalId);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.HANDED_OVER);
		assertSignals();
		rentalService.receive(borrower.getId(), rentalId);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.RECEIVED);
		assertSignals();
		rentalService.returnItem(borrower.getId(), rentalId);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.RETURNED);
		assertSignals();
		rentalService.complete(owner.getId(), rentalId);
		assertThat(rentalStatus(rentalId)).isEqualTo(RentalStatus.COMPLETED);
		assertSignals();
		verify(pushExecutor, never()).execute(any(Runnable.class));
	}

	@ParameterizedTest(name = "수락이 먼저 잠금={0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("동시에 수락과 수락 전 취소를 요청하면 먼저 잠근 쪽의 알림만 남는다")
	void acceptAndCancelRaceKeepsOnlyCommittedTransition(boolean acceptWins) throws Exception {
		long rentalId = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long ownerDevice = device(owner, "race-owner");
		long borrowerDevice = device(borrower, "race-borrower");
		Runnable accept = () -> rentalService.accept(owner.getId(), rentalId);
		Runnable cancel = () -> rentalService.cancel(borrower.getId(), rentalId, null);
		Runnable first = acceptWins ? accept : cancel;
		Runnable second = acceptWins ? cancel : accept;
		var changed = new CountDownLatch(1);
		var commit = new CountDownLatch(1);
		var workers = Executors.newFixedThreadPool(2);
		try {
			// 첫 요청이 옷 잠금을 잡아 상태를 바꾼 뒤 커밋을 기다리게 한다.
			var winner = workers.submit(() -> readCommitted().executeWithoutResult(status -> {
				first.run();
				changed.countDown();
				awaitSignal(commit);
			}));
			assertThat(changed.await(TIMEOUT, SECONDS)).as("첫 요청의 상태 변경").isTrue();

			// 두 번째 요청의 실제 MySQL 행 잠금 대기를 확인한 뒤 첫 요청을 커밋한다.
			var loser = workers.submit(() -> assertRentalError(second,
					acceptWins ? RentalErrorCode.CANCEL_REASON_REQUIRED : RentalErrorCode.INVALID_RENTAL_STATUS));
			await().atMost(TIMEOUT, SECONDS).until(this::isWaitingForClothingLock);
			commit.countDown();
			winner.get(TIMEOUT, SECONDS);
			loser.get(TIMEOUT, SECONDS);
		} finally {
			commit.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}

		// 수락이 먼저면 사유 없는 취소가 거절되고, 취소가 먼저면 수락할 수 없다.
		assertThat(rentalStatus(rentalId)).isEqualTo(acceptWins ? RentalStatus.ACCEPTED : RentalStatus.CANCELED);
		assertSignals(acceptWins
				? signal(borrower, NotificationType.ACCEPTED, rentalId, borrowerDevice)
				: signal(owner, NotificationType.CANCELED, rentalId, ownerDevice));
	}

	@Test
	@DisplayName("만료 후보 중 기한이 지난 신청에만 대여자에게 EXPIRED를 보낸다")
	void expiryNotifiesOnlyRequestsStillEligibleAfterCandidateSelection() {
		long due = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.minusSeconds(1), START);
		long accepted = rental(clothingId, owner, borrower, RentalStatus.ACCEPTED, NOW.minusSeconds(1), START);
		long canceled = rental(clothingId, owner, borrower, RentalStatus.CANCELED, NOW.minusSeconds(1), START);
		long notDue = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(1), START);
		long borrowerDevice = device(borrower, "expiry-borrower");
		device(owner, "expiry-owner");

		// 다른 요청이 먼저 수락·취소한 ID도 배치의 이전 후보 목록에 남아 있는 상황을 재현한다.
		doReturn(List.of(accepted, due, canceled, notDue)).when(rentals)
				.findOverdueRequestIds(eq(RentalStatus.REQUESTED), eq(NOW), any());
		assertThat(rentalExpiryService.expireOverdueRequests()).isOne();
		assertThat(rentalStatus(due)).isEqualTo(RentalStatus.EXPIRED);
		assertThat(rentalStatus(accepted)).isEqualTo(RentalStatus.ACCEPTED);
		assertThat(rentalStatus(canceled)).isEqualTo(RentalStatus.CANCELED);
		assertThat(rentalStatus(notDue)).isEqualTo(RentalStatus.REQUESTED);
		assertSignals(signal(borrower, NotificationType.EXPIRED, due, borrowerDevice));
	}

	@Test
	@DisplayName("두 만료 실행이 같은 후보를 잡아도 만료 알림과 작업은 하나씩만 남는다")
	void overlappingExpiryRunsNotifyOnce() throws Exception {
		long due = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.minusSeconds(1), START);
		long borrowerDevice = device(borrower, "expiry-concurrent");
		var selected = new CountDownLatch(2);
		var start = new CountDownLatch(1);
		var workers = Executors.newFixedThreadPool(2);

		// 두 실행이 같은 후보를 확보한 상태에서 함께 진행해 서비스의 잠금과 재검증을 거친다.
		doAnswer(invocation -> {
			selected.countDown();
			awaitSignal(start);
			return List.of(due);
		}).when(rentals).findOverdueRequestIds(eq(RentalStatus.REQUESTED), eq(NOW), any());
		try {
			var first = workers.submit(rentalExpiryService::expireOverdueRequests);
			var second = workers.submit(rentalExpiryService::expireOverdueRequests);
			assertThat(selected.await(TIMEOUT, SECONDS)).as("동일한 만료 후보를 두 실행이 확보").isTrue();
			start.countDown();
			assertThat(List.of(first.get(TIMEOUT, SECONDS), second.get(TIMEOUT, SECONDS)))
					.containsExactlyInAnyOrder(0, 1);
		} finally {
			start.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}

		assertThat(rentalStatus(due)).isEqualTo(RentalStatus.EXPIRED);
		assertSignals(signal(borrower, NotificationType.EXPIRED, due, borrowerDevice));
	}

	@Test
	@DisplayName("탈퇴자가 낸 신청은 옷 주인에게 취소, 받은 신청은 대여자에게 무효를 알린다")
	void deletionNotifiesBothRemainingCounterparties() {
		// 탈퇴자가 대여자인 신청과 옷 주인인 신청을 서로 다른 상대방으로 준비한다.
		User incomingBorrower = member(881003L, "알림받은신청상대");
		long outgoing = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long incoming = rental(clothing(borrower), borrower, incomingBorrower, RentalStatus.REQUESTED,
				NOW.plusHours(12), START);
		long outgoingDevice = device(owner, "withdraw-outgoing-owner");
		long incomingDevice = device(incomingBorrower, "withdraw-incoming-borrower");
		device(borrower, "withdraw-departing-member");

		// 실제 탈퇴 트랜잭션이 끝난 뒤 남은 두 상대방의 알림과 작업을 각각 확인한다.
		deleteMember(borrower, startSession(borrower));
		assertThat(rentalStatus(outgoing)).isEqualTo(RentalStatus.CANCELED);
		assertThat(rentalStatus(incoming)).isEqualTo(RentalStatus.INVALIDATED);
		assertSignals(
				signal(owner, NotificationType.CANCELED, outgoing, outgoingDevice),
				signal(incomingBorrower, NotificationType.INVALIDATED, incoming, incomingDevice));
	}

	@Test
	@DisplayName("탈퇴 중 같은 주인의 다른 옷을 신청하면 교착 없이 기존 신청만 취소되고 새 신청은 탈퇴로 거절된다")
	void concurrentDeletionAndRequestForSameOwnersOtherClothingRejectsDeletedBorrowerWithoutDeadlock() throws Exception {
		// 새 신청이 주인 A를 먼저 잠그도록 A와 탈퇴자 B의 실제 회원 ID 순서를 확인한다.
		assertThat(owner.getId()).isLessThan(borrower.getId());
		long outgoing = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long otherClothingId = clothing(owner);
		Long sessionId = startSession(borrower);

		// 주인의 기기가 두 대여도 기존 신청의 취소 알림은 한 건만 저장돼야 한다.
		long firstDevice = device(owner, "withdraw-race-first");
		long secondDevice = device(owner, "withdraw-race-second");

		// 탈퇴가 B를 잠근 뒤 A에게 취소 알림을 저장하기 직전에 멈춘다.
		var beforeCancellationNotice = new CountDownLatch(1);
		var resumeDeletion = new CountDownLatch(1);
		readCommitted().executeWithoutResult(status -> doAnswer(invocation -> {
			beforeCancellationNotice.countDown();
			awaitSignal(resumeDeletion);
			return invocation.callRealMethod();
		}).when(notificationService).notifyRental(any(), any(), eq(NotificationType.CANCELED)));

		var workers = Executors.newFixedThreadPool(2);
		try {
			// 탈퇴가 첫 옷의 신청을 취소하는 동안 B가 같은 주인의 다른 옷을 신청한다.
			var deletion = workers.submit(() -> deleteMember(borrower, sessionId));
			assertThat(beforeCancellationNotice.await(TIMEOUT, SECONDS)).as("취소 알림 저장 직전").isTrue();
			var request = workers.submit(() -> assertRentalError(
					() -> rentalService.request(borrower.getId(), otherClothingId, new RentalPeriod(START, END),
							TradeMethod.DIRECT, true),
					RentalErrorCode.RENTAL_PARTICIPANT_DELETED));

			// 탈퇴가 B만 잠그면 신청은 B에서, A까지 함께 잠그면 A에서 기다린다.
			await().atMost(TIMEOUT, SECONDS).until(() -> isWaitingForUserLock(owner.getId(), borrower.getId()));
			resumeDeletion.countDown();
			deletion.get(TIMEOUT, SECONDS);
			request.get(TIMEOUT, SECONDS);
		} finally {
			resumeDeletion.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}

		// 탈퇴와 기존 신청 취소가 커밋되고 다른 옷에는 B의 신청이 남지 않아야 한다.
		assertThat(users.findById(borrower.getId()).orElseThrow().getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(rentalStatus(outgoing)).isEqualTo(RentalStatus.CANCELED);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rentals WHERE clothing_id = ? AND borrower_id = ?",
				Integer.class, otherClothingId, borrower.getId())).isZero();

		// 새 신청 알림 없이 기존 신청의 취소 알림과 기기별 발송 작업만 남는다.
		assertSignals(
				signal(owner, NotificationType.CANCELED, outgoing, firstDevice),
				signal(owner, NotificationType.CANCELED, outgoing, secondDevice));
	}

	@Test
	@DisplayName("탈퇴 중 카카오 연결 해제에 실패하면 상대방 알림과 발송 작업이 함께 롤백된다")
	void deletionRollbackRemovesCounterpartyNotificationAndTask() {
		long outgoing = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.plusHours(12), START);
		long ownerDevice = device(owner, "withdraw-rollback-owner");
		Long sessionId = startSession(borrower);
		var noticesAtUnlink = new AtomicReference<List<Notice>>();
		var tasksAtUnlink = new AtomicReference<List<DeliveryTask>>();

		// 실제로 상대방에게 알림을 저장한 뒤 카카오 호출에서 실패하도록 주입한다.
		when(kakao.unlink(Long.parseLong(borrower.getKakaoId()))).thenAnswer(invocation -> {
			noticesAtUnlink.set(notices());
			tasksAtUnlink.set(tasks());
			throw new RestClientException("카카오 연결 해제 실패 테스트");
		});
		assertThatThrownBy(() -> deleteMember(borrower, sessionId))
				.isInstanceOfSatisfying(BaseException.class,
						error -> assertThat(error.getResponseCode()).isEqualTo(UserErrorCode.KAKAO_UNLINK_FAILED));

		// 중간에 저장된 적이 있어야 하며 실패 후에는 신청 상태와 알림·작업이 모두 원복된다.
		var expected = signal(owner, NotificationType.CANCELED, outgoing, ownerDevice);
		assertThat(noticesAtUnlink.get()).containsExactly(expected.notice());
		assertThat(tasksAtUnlink.get()).containsExactly(expected);
		assertThat(rentalStatus(outgoing)).isEqualTo(RentalStatus.REQUESTED);
		assertSignals();
		verify(pushExecutor, never()).execute(any(Runnable.class));
	}

	@Test
	@DisplayName("기한이 지난 뒤 탈퇴한 대여자의 신청은 만료되지만 알림과 작업이 생기지 않는다")
	void expirySkipsNotificationForDeletedBorrower() {
		long due = rental(clothingId, owner, borrower, RentalStatus.REQUESTED, NOW.minusSeconds(1), START);
		device(borrower, "expiry-deleted-member");

		// 실제 탈퇴는 이미 응답 기한을 넘긴 신청을 건드리지 않는다.
		deleteMember(borrower, startSession(borrower));
		assertThat(rentalStatus(due)).isEqualTo(RentalStatus.REQUESTED);
		assertSignals();

		// 만료 배치가 상태와 이력을 저장하더라도 탈퇴한 수신자의 알림함은 다시 채우지 않는다.
		assertThat(rentalExpiryService.expireOverdueRequests()).isOne();
		assertThat(rentalStatus(due)).isEqualTo(RentalStatus.EXPIRED);
		assertThat(jdbc.queryForList("SELECT to_status FROM rental_status_logs WHERE rental_id = ?", String.class, due))
				.containsExactly("EXPIRED");
		assertSignals();
		verify(pushExecutor, never()).execute(any(Runnable.class));
	}

	private User member(long kakaoId, String nickname) {
		User member = users.saveAndFlush(User.builder().kakaoId(Long.toString(kakaoId)).nickname(nickname)
				.phone("01012345678").build());
		memberIds.add(member.getId());
		return member;
	}

	private long clothing(User clothingOwner) {
		// 정상 신청과 잠금 검증에 사용할 옷을 실제 스키마에 저장한다.
		long id = insert("""
				INSERT INTO clothes (owner_id, region_id, title, category, size, rental_fee, laundry_by,
				    laundry_method, status, created_at, updated_at)
				VALUES (?, 14, '알림 테스트 옷', 'TOP', 'M', 10000, 'BORROWER', 'DRY_CLEAN', 'AVAILABLE', NOW(6), NOW(6))
				""", clothingOwner.getId());
		clothingIds.add(id);
		return id;
	}

	private long rental(long clothesId, User clothesOwner, User applicant, RentalStatus status, LocalDateTime expiresAt,
			LocalDate startDate) {
		// 이전 상태의 알림을 만들지 않도록 각 테스트가 필요한 대여 상태를 직접 준비한다.
		LocalDateTime requestedAt = expiresAt.minusHours(48);
		return insert("""
				INSERT INTO rentals (clothing_id, owner_id, borrower_id, start_date, end_date, trade_method,
				    applied_rental_fee, applied_laundry_by, applied_laundry_method, status, rules_agreed_at,
				    requested_at, expires_at, accepted_at, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, 'DIRECT', 10000, 'BORROWER', 'DRY_CLEAN', ?, ?, ?, ?, ?, NOW(6), NOW(6))
				""", clothesId, clothesOwner.getId(), applicant.getId(), startDate, startDate.plusDays(2), status.name(),
				requestedAt, requestedAt, expiresAt, status == RentalStatus.ACCEPTED ? requestedAt.plusHours(1) : null);
	}

	private long device(User member, String token) {
		return insert("""
				INSERT INTO push_devices (user_id, token, last_registered_at, created_at, updated_at)
				VALUES (?, ?, NOW(6), NOW(6), NOW(6))
				""", member.getId(), token);
	}

	private void checkpointPhotos(long rentalId, User uploader, String stage) {
		// 상태 전이에 필요한 사진 메타데이터만 저장한다.
		List<String> parts = List.of("FRONT", "BACK", "LABEL");
		for (int index = 0; index < parts.size(); index++) {
			String part = parts.get(index);
			jdbc.update("""
					INSERT INTO rental_photos (rental_id, uploader_id, stage, photo_part, image_key, sort_order,
					    server_received_at, created_at, updated_at)
					VALUES (?, ?, ?, ?, ?, ?, NOW(6), NOW(6), NOW(6))
					""", rentalId, uploader.getId(), stage, part, "test/" + rentalId + "/" + stage + "/" + part, index);
		}
	}

	private List<Notice> notices() {
		return jdbc.query("SELECT user_id, type, rental_id FROM notifications", (row, index) ->
				new Notice(row.getLong("user_id"), NotificationType.valueOf(row.getString("type")), row.getLong("rental_id")));
	}

	private List<DeliveryTask> tasks() {
		// 작업과 알림을 조인해 수신자·타입·대여 ID뿐 아니라 실제 작업의 기기 ID도 비교한다.
		return jdbc.query("""
				SELECT n.user_id, n.type, n.rental_id, t.push_device_id
				FROM push_delivery_tasks t JOIN notifications n ON n.id = t.notification_id
				""", (row, index) -> new DeliveryTask(
				new Notice(row.getLong("user_id"), NotificationType.valueOf(row.getString("type")), row.getLong("rental_id")),
				row.getLong("push_device_id")));
	}

	private void assertSignals(DeliveryTask... expected) {
		// 여러 기기가 공유하는 기대 알림만 합쳐 실제 알림 행의 중복은 검출한다.
		List<Notice> expectedNotices = List.of(expected).stream().map(DeliveryTask::notice).distinct().toList();
		assertThat(notices()).containsExactlyInAnyOrderElementsOf(expectedNotices);
		assertThat(tasks()).containsExactlyInAnyOrder(expected);
	}

	private DeliveryTask signal(User recipient, NotificationType type, long rentalId, long deviceId) {
		return new DeliveryTask(new Notice(recipient.getId(), type, rentalId), deviceId);
	}

	private RentalStatus rentalStatus(long rentalId) {
		return RentalStatus.valueOf(jdbc.queryForObject("SELECT status FROM rentals WHERE id = ?", String.class, rentalId));
	}

	private Long startSession(User member) {
		long kakaoId = Long.parseLong(member.getKakaoId());
		when(kakao.unlink(kakaoId)).thenReturn(KakaoUnlinkResult.UNLINKED);
		members.login(member.getKakaoId());
		return sessions.findByUserId(member.getId()).orElseThrow().getId();
	}

	private void deleteMember(User member, Long sessionId) {
		userDeleteService.deleteUser(member.getId(), sessionId, new UserDeleteRequest(null, null));
	}

	private TransactionTemplate readCommitted() {
		var transaction = new TransactionTemplate(transactionManager);
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		return transaction;
	}

	private boolean isWaitingForClothingLock() {
		// 경쟁 요청이 호출만 된 상태와 실제 옷 행 잠금을 기다리는 상태를 구분한다.
		// performance_schema 락 정보는 일반 계정이 읽을 수 없어 root 연결로 조회한다.
		return MySqlRootJdbc.of(connectionDetails).queryForObject("""
				SELECT COUNT(*)
				FROM performance_schema.data_lock_waits w
				JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
				WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'clothes'
				""", Integer.class) > 0;
	}

	private boolean isWaitingForUserLock(long ownerId, long applicantId) {
		// 두 회원의 기본 키 행에서 실제 배타 잠금 대기가 생겼을 때만 멈춘 트랜잭션을 재개한다.
		return MySqlRootJdbc.of(connectionDetails).queryForObject("""
				SELECT COUNT(*)
				FROM performance_schema.data_lock_waits w
				JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
				WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'users'
				  AND l.INDEX_NAME = 'PRIMARY' AND l.LOCK_MODE LIKE 'X%'
				  AND l.LOCK_DATA IN (?, ?)
				""", Integer.class, Long.toString(ownerId), Long.toString(applicantId)) > 0;
	}

	private static void awaitSignal(CountDownLatch signal) {
		try {
			assertThat(signal.await(TIMEOUT * 2, SECONDS)).as("경합 요청 재개 신호").isTrue();
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new AssertionError(exception);
		}
	}

	private static void assertRentalError(Runnable action, RentalErrorCode expected) {
		assertThatThrownBy(action::run).isInstanceOfSatisfying(RentalException.class,
				error -> assertThat(error.getResponseCode()).isEqualTo(expected));
	}

	private long insert(String sql, Object... parameters) {
		// 생성된 ID를 실제 반환값으로 받아 다른 테스트의 자동 증가 순서에 의존하지 않는다.
		var keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int index = 0; index < parameters.length; index++) {
				statement.setObject(index + 1, parameters[index]);
			}
			return statement;
		}, keys);
		return keys.getKey().longValue();
	}

	private record Notice(long userId, NotificationType type, long rentalId) {
	}

	private record DeliveryTask(Notice notice, long deviceId) {
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestConfig {

		@Bean
		@Primary
		Clock rentalNotificationClock() {
			// 대여의 날짜와 자동 만료 조건이 실행 시점에 따라 달라지지 않게 한다.
			return Clock.fixed(NOW.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);
		}

		@Bean
		RecordingPushSender rentalNotificationSender() {
			// Firebase 키 없이도 실제 서비스가 발송 작업을 등록하도록 테스트 발송기를 주입한다.
			return new RecordingPushSender();
		}
	}
}
