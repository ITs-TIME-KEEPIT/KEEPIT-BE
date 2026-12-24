package com.keepit.notification.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.support.MySqlRootJdbc;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.config.ClockConfig;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.push.FcmPushSender;
import com.keepit.notification.push.PushSendResult;
import com.keepit.notification.push.RecordingPushSender;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.user.entity.User;
import com.keepit.user.fixture.DeletedUserFixture;
import com.keepit.user.repository.UserRepository;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"firebase.service-account-file=", "keepit.notification.push-retry-cron=-"})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, PushDeliveryServiceTest.FixedTimeConfiguration.class})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PushDeliveryServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 23, 14, 30);
	private static final int TIMEOUT = 15;

	@Autowired private NotificationService notifications;
	@Autowired private PushDeliveryService delivery;
	@Autowired private FcmPushSender realSender;
	@Autowired private UserRepository users;
	@Autowired private RentalRepository rentals;
	@Autowired private KakaoMemberService members;
	@Autowired private TransactionTemplate transaction;
	@Autowired private DataSource dataSource;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JdbcConnectionDetails connectionDetails;
	@Autowired private MockMvc mvc;
	@Autowired private AtomicReference<Instant> testTime;
	@MockitoSpyBean private RecordingPushSender sender;
	@MockitoSpyBean(name = "pushDeliveryExecutor") private ThreadPoolTaskExecutor executor;

	private User recipient;
	private User owner;
	private Rental rental;
	private Long clothingId;
	private Long rentalId;

	@BeforeEach
	void setUp() {
		// 각 테스트가 자체 시각과 커밋된 두 회원의 대여를 사용하게 한다.
		setTime(NOW);
		sender.reset();
		recipient = users.saveAndFlush(User.builder().kakaoId("push-delivery-recipient")
				.nickname("푸시수신테스트").phone("01012345678").build());
		owner = users.saveAndFlush(User.builder().kakaoId("push-delivery-owner")
				.nickname("푸시소유테스트").phone("01012345679").build());
		clothingId = insert("""
				INSERT INTO clothes (owner_id, region_id, title, category, size, rental_fee, laundry_by,
				    laundry_method, status, created_at, updated_at)
				VALUES (?, 14, '테스트 셔츠', 'TOP', 'M', 10000, 'BORROWER', 'DRY_CLEAN', 'AVAILABLE', NOW(6), NOW(6))
				""", owner.getId());
		rentalId = insert("""
				INSERT INTO rentals (clothing_id, owner_id, borrower_id, start_date, end_date, trade_method,
				    applied_rental_fee, applied_laundry_by, applied_laundry_method, status, rules_agreed_at,
				    requested_at, expires_at, created_at, updated_at)
				VALUES (?, ?, ?, '2026-12-26', '2026-12-27', 'DIRECT', 10000, 'BORROWER', 'DRY_CLEAN', 'ACCEPTED',
				        ?, ?, ?, NOW(6), NOW(6))
				""", clothingId, owner.getId(), recipient.getId(), NOW, NOW, NOW.plusDays(1));
		rental = rentals.findById(rentalId).orElseThrow();
	}

	@AfterEach
	void cleanUp() throws Exception {
		// 커밋 후 실행기가 작업을 끝낼 때까지 기다린 뒤 이번 테스트의 행만 FK 순서대로 지운다.
		awaitFirstDispatch();
		for (User member : List.of(recipient, owner)) {
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", member.getId());
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", member.getId());
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", member.getId());
		}
		jdbc.update("DELETE FROM rentals WHERE id = ?", rentalId);
		jdbc.update("DELETE FROM clothes WHERE id = ?", clothingId);
		jdbc.update("DELETE FROM users WHERE id IN (?, ?)", recipient.getId(), owner.getId());
	}

	@Test
	@DisplayName("대여 트랜잭션 밖에서 알림을 저장할 수 없다")
	void notificationRequiresTransaction() {
		// 트랜잭션 없이 진입하면 MANDATORY 위반으로 아무 행도 저장되지 않는다.
		assertThatThrownBy(this::notifyRecipient).isInstanceOf(IllegalTransactionStateException.class);
		assertThat(notificationIds()).isEmpty();
		assertThat(sender.calls()).isEmpty();
	}

	@Test
	@DisplayName("커밋 전에는 호출하지 않고, 커밋된 작업이 별도 연결에 보인 뒤 첫 발송을 한다")
	void dispatchesOnlyAfterCommit() throws Exception {
		// SDK 경계에 도달했을 때 요청과 별도인 연결에서 이미 커밋된 행을 읽는다.
		String token = "push-after-commit";
		long deviceId = addDevice(recipient, token);
		var visibleAtSend = new AtomicInteger(-1);
		sender.onSend(token, message -> {
			visibleAtSend.set(countCommittedTasks(deviceId));
			return new PushSendResult.Sent();
		});

		// 같은 트랜잭션 안에는 알림과 대기 작업이 있지만 발송기는 아직 호출되지 않는다.
		transaction.executeWithoutResult(status -> {
			notifyRecipient();
			assertThat(notificationIds()).hasSize(1);
			assertThat(taskRows(deviceId)).hasSize(1);
			assertThat(sender.calls()).isEmpty();
		});

		// 재시도 호출 없이 첫 시도가 한 번 실행되고 성공한 작업만 지워진다.
		awaitFirstDispatch();
		assertThat(visibleAtSend.get()).isOne();
		assertThat(sender.sentTokens()).containsExactly(token);
		assertThat(sender.calls().get(0).message().data())
				.containsEntry("notificationId", notificationIds().get(0).toString());
		assertThat(taskRows(deviceId)).isEmpty();
		assertThat(deviceIds(recipient)).containsExactly(deviceId);
	}

	@Test
	@DisplayName("롤백하면 알림·작업이 사라지고 이후 재시도 주기에도 발송하지 않는다")
	void rollsBackNotificationAndTaskWithoutDispatch() throws Exception {
		long deviceId = addDevice(recipient, "push-rollback");
		transaction.executeWithoutResult(status -> {
			// 롤백 직전 두 행이 존재해야 저장을 생략한 구현을 검출할 수 있다.
			notifyRecipient();
			assertThat(notificationIds()).hasSize(1);
			assertThat(taskRows(deviceId)).hasSize(1);
			status.setRollbackOnly();
		});

		// 원래 거래의 롤백 이후 첫 시도와 재시도 모두 전송할 작업이 없다.
		awaitFirstDispatch();
		delivery.retryDueTasks();
		assertThat(notificationIds()).isEmpty();
		assertThat(taskRows(deviceId)).isEmpty();
		assertThat(sender.calls()).isEmpty();
	}

	@Test
	@DisplayName("첫 발송이 지연돼도 원래 요청은 먼저 반환되고 DB에 커밋된다")
	void returnsFromRequestWhileDispatchIsBlocked() throws Exception {
		String token = "push-slow-dispatch";
		long deviceId = addDevice(recipient, token);
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		blockSend(token, entered, resume);
		var requests = Executors.newSingleThreadExecutor();
		try {
			// 가짜 발송기를 멈춘 상태에서도 원래 트랜잭션 호출이 완료되는지 본다.
			var request = requests.submit(this::commitNotification);
			assertThat(entered.await(TIMEOUT, SECONDS)).as("첫 발송 진입").isTrue();
			request.get(TIMEOUT, SECONDS);
			assertThat(countCommittedTasks(deviceId)).isOne();
			assertThat(notificationIds()).hasSize(1);
		} finally {
			resume.countDown();
			requests.shutdownNow();
			assertThat(requests.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
		awaitFirstDispatch();
		assertThat(taskRows(deviceId)).isEmpty();
	}

	@Test
	@DisplayName("같은 수신자의 발송이 멈춰 있어도 새 알림과 작업은 커밋된다")
	void commitsAnotherNotificationWhileSendIsBlocked() throws Exception {
		// 수신자 기기 한 대의 첫 발송을 멈춰 발송 트랜잭션이 기기 잠금을 유지하게 한다.
		String token = "push-notification-during-send";
		long deviceId = addDevice(recipient, token);
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		blockSend(token, entered, resume);
		var requests = Executors.newSingleThreadExecutor();
		try {
			commitNotification();
			assertThat(entered.await(TIMEOUT, SECONDS)).as("첫 알림 발송 진입").isTrue();

			// 새 트랜잭션의 완료와 기기 잠금 대기 중 어느 쪽이 먼저 관찰되는지 확인한다.
			var saving = requests.submit(this::commitNotification);
			await().atMost(TIMEOUT, SECONDS).until(() -> saving.isDone() || isWaitingForDeviceLock());
			assertThat(saving).as("첫 발송을 재개하기 전에 새 알림 저장을 완료해야 한다").isDone();
			saving.get(TIMEOUT, SECONDS);

			// 별도 연결에서 두 알림과 작업이 보이고 발송 큐에는 첫 호출만 진행 중이어야 한다.
			assertThat(notificationIds()).hasSize(2);
			assertThat(countCommittedTasks(deviceId)).isEqualTo(2);
			assertThat(sender.sentTokens()).containsExactly(token);
		} finally {
			// 실패하더라도 발송을 풀고 저장 스레드가 트랜잭션을 마칠 때까지 기다린다.
			resume.countDown();
			requests.shutdown();
			assertThat(requests.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
		awaitFirstDispatch();
		assertThat(taskRows(deviceId)).isEmpty();
	}

	@Test
	@DisplayName("수신자 기기가 없으면 알림만 저장한다")
	void savesOnlyNotificationWhenRecipientHasNoDevices() throws Exception {
		// 다른 회원에게 기기가 있어도 수신자에게 기기가 없는 경우를 확인한다.
		long otherDevice = addDevice(owner, "push-unrelated-device");
		commitNotification();
		awaitFirstDispatch();
		assertThat(notificationIds()).hasSize(1);
		assertThat(taskRows(otherDevice)).isEmpty();
		assertThat(sender.calls()).isEmpty();
	}

	@Test
	@DisplayName("Firebase 키가 없어 발송이 꺼져 있으면 수신자 기기가 있어도 알림만 저장한다")
	void savesOnlyNotificationWhenFirebaseIsDisabled() throws Exception {
		// 비활성 여부는 키 없이 켠 실제 FCM 발송기에서 읽고 가짜 발송기로 호출 여부를 검사한다.
		assertThat(realSender.isEnabled()).isFalse();
		doAnswer(invocation -> realSender.isEnabled()).when(sender).isEnabled();
		long deviceId = addDevice(recipient, "push-disabled");
		commitNotification();
		awaitFirstDispatch();
		delivery.retryDueTasks();
		assertThat(notificationIds()).hasSize(1);
		assertThat(taskRows(deviceId)).isEmpty();
		assertThat(sender.calls()).isEmpty();
	}

	@Test
	@DisplayName("탈퇴한 수신자에게는 알림도 발송 작업도 만들지 않는다")
	void skipsDeletedRecipient() throws Exception {
		DeletedUserFixture.markDeleted(jdbc, recipient.getId());
		User deleted = users.findById(recipient.getId()).orElseThrow();
		// 탈퇴자에게 연결된 대여 상태가 나중에 바뀌어도 알림함을 다시 채우지 않는다.
		transaction.executeWithoutResult(status -> notifications.notifyRental(deleted, rental, NotificationType.EXPIRED));
		awaitFirstDispatch();
		assertThat(notificationIds()).isEmpty();
		assertThat(sender.calls()).isEmpty();
	}

	@Test
	@DisplayName("실행기가 첫 발송을 거절해도 작업을 보존하고 다음 주기에 처리한다")
	void recoversAfterExecutorRejectionWithoutLeakingError(CapturedOutput output) throws Exception {
		String token = "push-private-rejected-token";
		long deviceId = addDevice(recipient, token);
		// 커밋 콜백의 첫 제출만 거절하고 예외에 섞인 토큰과 원문을 로그에 남기지 않는지 확인한다.
		doThrow(new RejectedExecutionException("private rejection message " + token))
				.doCallRealMethod().when(executor).execute(any(Runnable.class));
		commitNotification();
		awaitFirstDispatch();
		assertThat(sender.calls()).isEmpty();
		assertThat(onlyTask(deviceId).attempts()).isZero();
		assertThat(onlyTask(deviceId).nextAttemptAt()).isEqualTo(NOW);
		assertThat(output.getAll()).doesNotContain(token, "private rejection message");

		// 주기 재시도에서 즉시 실행할 작업으로 다시 읽는다.
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);
		assertThat(taskRows(deviceId)).isEmpty();
		assertThat(notificationIds()).hasSize(1);
	}

	@Test
	@DisplayName("커밋 후 서버가 종료돼 첫 발송을 실행하지 못해도 다음 주기에 복구한다")
	void recoversCommittedWorkAfterFirstDispatchIsLost() throws Exception {
		String token = "push-lost-first-dispatch";
		long deviceId = addDevice(recipient, token);
		var dropped = new AtomicInteger();
		// 첫 제출을 받되 실행하지 않아 작업이 커밋된 직후 프로세스가 종료된 상황을 만든다.
		doAnswer(invocation -> {
			dropped.incrementAndGet();
			return null;
		}).doCallRealMethod().when(executor).execute(any(Runnable.class));
		commitNotification();
		awaitFirstDispatch();
		assertThat(dropped.get()).isOne();
		assertThat(onlyTask(deviceId).attempts()).isZero();
		assertThat(sender.calls()).isEmpty();

		// 다음 실행은 DB의 대기 작업만 사용해 첫 시도를 이어 간다.
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);
		assertThat(taskRows(deviceId)).isEmpty();
	}

	@Test
	@DisplayName("여러 기기 중 실패한 기기만 재시도하며 알림과 기기 행은 그대로 남는다")
	void retriesOnlyFailedDeviceForTheExistingNotification() throws Exception {
		String success = "push-partial-success";
		String failure = "push-partial-failure";
		long successfulDevice = addDevice(recipient, success);
		long retryDevice = addDevice(recipient, failure);
		sender.respondWith(failure, new PushSendResult.RetryableFailure("UNAVAILABLE", null));

		// 첫 시도에서는 두 기기에 같은 알림을 보내고 실패한 작업 하나만 남긴다.
		commitNotification();
		awaitFirstDispatch();
		var originalNotifications = notificationIds();
		assertThat(originalNotifications).hasSize(1);
		assertThat(sender.sentTokens()).containsExactlyInAnyOrder(success, failure);
		assertThat(sender.calls()).allSatisfy(call -> assertThat(call.message().data())
				.containsEntry("notificationId", originalNotifications.get(0).toString()));
		assertThat(taskRows(successfulDevice)).isEmpty();
		var pending = onlyTask(retryDevice);
		assertThat(pending.attempts()).isOne();
		assertThat(pending.errorCode()).isEqualTo("UNAVAILABLE");

		// 실패한 작업의 예약 시각에만 재시도하고 새 알림을 만들지 않는다.
		setTime(pending.nextAttemptAt());
		sender.respondWith(failure, new PushSendResult.Sent());
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).hasSize(3).endsWith(failure);
		assertThat(taskRows(retryDevice)).isEmpty();
		assertThat(deviceIds(recipient)).containsExactlyInAnyOrder(successfulDevice, retryDevice);
		assertThat(notificationIds()).isEqualTo(originalNotifications);
	}

	@Test
	@DisplayName("알림 수신자와 현재 기기 주인이 다르면 발송 없이 해당 작업을 지운다")
	void discardsTaskForDeviceWithDifferentOwner() {
		long notificationId = addNotification();
		long deviceId = addDevice(recipient, "push-moved-device");
		addTask(notificationId, deviceId, NOW);

		// 등록 API의 선행 정리를 우회해 기기 주인이 바뀐 작업을 방어적으로 처리하는지 확인한다.
		jdbc.update("UPDATE push_devices SET user_id = ? WHERE id = ?", owner.getId(), deviceId);
		delivery.retryDueTasks();
		assertThat(sender.calls()).isEmpty();
		assertThat(taskRows(deviceId)).isEmpty();
		assertThat(deviceIds(owner)).containsExactly(deviceId);
		assertThat(notificationIds()).containsExactly(notificationId);
	}

	@Test
	@DisplayName("UNREGISTERED는 해당 기기와 그 기기의 모든 작업만 제거한다")
	void unregistersOnlyTheReportedDevice() {
		String unregistered = "push-unregistered";
		long removed = addDevice(recipient, unregistered);
		long retained = addDevice(recipient, "push-retained");
		long firstNotification = addNotification();
		long otherNotification = addNotification();
		addTask(firstNotification, removed, NOW);
		addTask(otherNotification, removed, NOW.plusHours(1));
		long retainedTask = addTask(firstNotification, retained, NOW.plusHours(1));
		sender.respondWith(unregistered, new PushSendResult.Unregistered());

		// 시도한 작업뿐 아니라 그 기기의 미래 작업도 외래 키로 삭제되고 다른 기기 작업은 남는다.
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(unregistered);
		assertThat(deviceIds(recipient)).containsExactly(retained);
		assertThat(taskRows(removed)).isEmpty();
		assertThat(onlyTask(retained).id()).isEqualTo(retainedTask);
		assertThat(notificationIds()).containsExactly(firstNotification, otherNotification);
	}

	@Test
	@DisplayName("공유 잠금 중 UNREGISTERED는 현재 작업만 지우고 다음 주기에 기기를 지운다")
	void deletesOnlyCurrentTaskOnUnregisteredWhileDeviceIsShareLocked() throws Exception {
		// 현재 주기에는 첫 작업만 대상이 되고 같은 기기의 다음 작업은 예약 시각까지 남겨 둔다.
		String token = "push-unregistered-share-locked";
		long deviceId = addDevice(recipient, token);
		long firstNotification = addNotification();
		long nextNotification = addNotification();
		LocalDateTime nextDue = NOW.plusHours(1);
		addTask(firstNotification, deviceId, NOW);
		long nextTask = addTask(nextNotification, deviceId, nextDue);
		sender.respondWith(token, new PushSendResult.Unregistered());

		var worker = Executors.newSingleThreadExecutor();
		try {
			// 별도 연결에서 기기 공유 잠금을 유지한 채 발송 트랜잭션을 실행한다.
			try (var connection = dataSource.getConnection()) {
				connection.setAutoCommit(false);
				try {
					try (var statement = connection.prepareStatement("SELECT id FROM push_devices WHERE id = ? FOR SHARE")) {
						statement.setLong(1, deviceId);
						try (var rows = statement.executeQuery()) {
							assertThat(rows.next()).as("공유 잠금을 잡을 기기 행").isTrue();
						}
					}

					// 삭제용 배타 잠금을 기다리지 않고 발송과 현재 작업 삭제를 마쳐야 한다.
					var retry = worker.submit(delivery::retryDueTasks);
					await().atMost(TIMEOUT, SECONDS).until(() -> retry.isDone() || isWaitingForDeviceLock());
					assertThat(retry).as("기기 공유 잠금 중 재시도 완료").isDone();
					retry.get(TIMEOUT, SECONDS);
					assertThat(sender.sentTokens()).containsExactly(token);
					assertThat(sender.calls().get(0).message().data()).containsEntry("notificationId", Long.toString(firstNotification));
					assertThat(deviceIds(recipient)).containsExactly(deviceId);
					assertThat(onlyTask(deviceId).id()).isEqualTo(nextTask);
				} finally {
					connection.rollback();
				}
			}

			// 잠금을 푼 뒤 다음 주기에는 남은 작업을 보내고 기기와 작업을 정리한다.
			setTime(nextDue);
			worker.submit(delivery::retryDueTasks).get(TIMEOUT, SECONDS);
			assertThat(sender.sentTokens()).containsExactly(token, token);
			assertThat(sender.calls().get(1).message().data()).containsEntry("notificationId", Long.toString(nextNotification));
			assertThat(deviceIds(recipient)).isEmpty();
			assertThat(taskRows(deviceId)).isEmpty();
			assertThat(notificationIds()).containsExactly(firstNotification, nextNotification);
		} finally {
			worker.shutdownNow();
			assertThat(worker.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
	}

	@Test
	@DisplayName("THIRD_PARTY_AUTH_ERROR는 기기를 보존하고 해당 작업만 즉시 중단한다")
	void stopsImmediatelyOnPermanentError() {
		String token = "push-permanent-auth";
		long deviceId = addDevice(recipient, token);
		addTask(addNotification(), deviceId, NOW);
		sender.respondWith(token, new PushSendResult.PermanentFailure("THIRD_PARTY_AUTH_ERROR"));

		// 실패 코드와 중단 시각을 기록하되 기기는 삭제하지 않는다.
		delivery.retryDueTasks();
		var stopped = onlyTask(deviceId);
		assertThat(stopped.attempts()).isOne();
		assertThat(stopped.errorCode()).isEqualTo("THIRD_PARTY_AUTH_ERROR");
		assertThat(stopped.stoppedAt()).isEqualTo(NOW);
		assertThat(deviceIds(recipient)).containsExactly(deviceId);
		setTime(NOW.plusDays(1));
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);
	}

	@Test
	@DisplayName("실패 시각에서 1·2·4·8분 뒤에 재시도하고 다섯 번째 실패에서 중단한다")
	void backsOffFromActualFailureTimeAndStopsAtFifthFailure() {
		String token = "push-backoff";
		long deviceId = addDevice(recipient, token);
		addTask(addNotification(), deviceId, NOW.minusHours(1));
		var failedAt = new AtomicReference<LocalDateTime>();
		sender.onSend(token, message -> {
			// 스캔 시각과 발송 결과를 받은 시각이 달라지도록 발송 중에만 시계를 옮긴다.
			LocalDateTime completion = LocalDateTime.ofInstant(testTime.get(), ClockConfig.SEOUL).plusSeconds(20);
			setTime(completion);
			failedAt.set(completion);
			return new PushSendResult.RetryableFailure("UNAVAILABLE", null);
		});

		// 랜덤 지연은 범위로 검사하고 다음 주기는 실제로 저장된 시각에 맞춘다.
		long[] backoffMinutes = {1, 2, 4, 8};
		for (int index = 0; index < backoffMinutes.length; index++) {
			delivery.retryDueTasks();
			var pending = onlyTask(deviceId);
			assertThat(pending.attempts()).isEqualTo(index + 1);
			assertThat(pending.errorCode()).isEqualTo("UNAVAILABLE");
			LocalDateTime earliest = failedAt.get().plusMinutes(backoffMinutes[index]);
			assertThat(pending.nextAttemptAt()).isBetween(earliest, earliest.plusSeconds(15));
			assertThat(pending.stoppedAt()).isNull();
			setTime(pending.nextAttemptAt());
		}

		// 다섯 번째 실패의 시각을 중단 시각으로 기록하고 여섯 번째 호출은 만들지 않는다.
		delivery.retryDueTasks();
		var stopped = onlyTask(deviceId);
		assertThat(stopped.attempts()).isEqualTo(5);
		assertThat(stopped.stoppedAt()).isEqualTo(failedAt.get());
		setTime(failedAt.get().plusDays(1));
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).hasSize(5).containsOnly(token);
	}

	@Test
	@DisplayName("Retry-After가 기본 간격보다 길면 그 시각 전에는 발송하지 않는다")
	void honorsLongerRetryAfter() {
		String token = "push-retry-after";
		long deviceId = addDevice(recipient, token);
		addTask(addNotification(), deviceId, NOW);
		LocalDateTime retryAfter = NOW.plusMinutes(12);
		sender.respondWith(token, new PushSendResult.RetryableFailure("QUOTA_EXCEEDED",
				retryAfter.atZone(ClockConfig.SEOUL).toInstant()));

		// 헤더로 받은 시각에만 지연을 더하고 그 직전에 다시 실행해도 발송하지 않는다.
		delivery.retryDueTasks();
		var pending = onlyTask(deviceId);
		assertThat(pending.nextAttemptAt()).isBetween(retryAfter, retryAfter.plusSeconds(15));
		setTime(retryAfter.minusSeconds(1));
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);

		// 실제 예약 시각에는 같은 작업이 처리된다.
		sender.respondWith(token, new PushSendResult.Sent());
		setTime(pending.nextAttemptAt());
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token, token);
		assertThat(taskRows(deviceId)).isEmpty();
	}

	@Test
	@DisplayName("중단된 작업은 건너뛰고 운영자가 초기화하면 다시 처리한다")
	void resumesWhenStoppedTaskIsReset() {
		String token = "push-manual-reset";
		long deviceId = addDevice(recipient, token);
		long taskId = addTask(addNotification(), deviceId, NOW.minusMinutes(1));
		jdbc.update("""
				UPDATE push_delivery_tasks SET attempt_count = 5, stopped_at = ?, last_error_code = 'UNAVAILABLE'
				WHERE id = ?
				""", NOW.minusMinutes(1), taskId);
		delivery.retryDueTasks();
		assertThat(sender.calls()).isEmpty();
		assertThat(onlyTask(deviceId).attempts()).isEqualTo(5);

		// 계획서의 운영자 초기화 SQL을 적용한 뒤 같은 작업이 다음 실행에서 다시 선택된다.
		jdbc.update("""
				UPDATE push_delivery_tasks SET attempt_count = 0, stopped_at = NULL, next_attempt_at = ? WHERE id = ?
				""", NOW, taskId);
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);
		assertThat(taskRows(deviceId)).isEmpty();
	}

	@Test
	@DisplayName("첫 작업의 DB 삭제가 실패해도 다음 작업의 커밋을 막지 않는다")
	void isolatesDatabaseFailureToOneTask() {
		long blockedDevice = addDevice(recipient, "push-db-blocked");
		long healthyDevice = addDevice(recipient, "push-db-healthy");
		long notificationId = addNotification();
		long blockedTask = addTask(notificationId, blockedDevice, NOW.minusMinutes(1));
		addTask(notificationId, healthyDevice, NOW);

		// 전용 스키마에서 첫 작업 삭제만 DB가 거절하게 해 실제 트랜잭션 실패를 만든다.
		// binlog가 켜진 컨테이너에서는 일반 계정이 트리거를 만들 수 없어 root 연결을 쓴다.
		JdbcTemplate rootJdbc = MySqlRootJdbc.of(connectionDetails);
		rootJdbc.execute("""
				CREATE TRIGGER push_test_reject_delete BEFORE DELETE ON push_delivery_tasks FOR EACH ROW
				BEGIN
				    IF OLD.id = %d THEN
				        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'push test row deletion rejected';
				    END IF;
				END
				""".formatted(blockedTask));
		try {
			delivery.retryDueTasks();
			assertThat(sender.sentTokens()).containsExactly("push-db-blocked", "push-db-healthy");
			assertThat(onlyTask(blockedDevice).attempts()).isZero();
			assertThat(taskRows(healthyDevice)).isEmpty();
		} finally {
			// 이후 테스트의 정리나 재시도가 임시 트리거의 영향을 받지 않게 한다.
			rootJdbc.execute("DROP TRIGGER push_test_reject_delete");
		}
	}

	@Test
	@DisplayName("발송 경계에서 예기치 못한 예외가 나도 토큰과 예외 원문을 기록하지 않는다")
	void hidesUnexpectedSenderException(CapturedOutput output) {
		String token = "push-private-unexpected-token";
		long deviceId = addDevice(recipient, token);
		addTask(addNotification(), deviceId, NOW);
		sender.onSend(token, message -> {
			throw new IllegalStateException("private SDK failure " + token);
		});

		// 발송 시도는 있었지만 예외 정보가 로그에 남지 않고 작업은 DB에 남는다.
		delivery.retryDueTasks();
		assertThat(sender.sentTokens()).containsExactly(token);
		assertThat(taskRows(deviceId)).hasSize(1);
		assertThat(output.getAll()).doesNotContain(token, "private SDK failure");
	}

	@Test
	@DisplayName("재시도가 겹쳐도 발송 중인 작업을 중복 전송하지 않고 다른 기기는 처리한다")
	void overlappingRetriesSkipLockedDeviceAndProcessOtherDevice() throws Exception {
		String blocked = "push-concurrent-blocked";
		String other = "push-concurrent-other";
		long blockedDevice = addDevice(recipient, blocked);
		long otherDevice = addDevice(recipient, other);
		long notificationId = addNotification();
		addTask(notificationId, blockedDevice, NOW.minusMinutes(1));
		addTask(notificationId, otherDevice, NOW);
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		blockSend(blocked, entered, resume);
		var workers = Executors.newFixedThreadPool(2);
		try {
			// 첫 실행이 한 기기에서 대기하는 동안 다른 실행이 다음 기기를 보낼 수 있어야 한다.
			var first = workers.submit(delivery::retryDueTasks);
			assertThat(entered.await(TIMEOUT, SECONDS)).as("첫 작업 발송 진입").isTrue();
			workers.submit(delivery::retryDueTasks).get(TIMEOUT, SECONDS);
			assertThat(sender.sentTokens()).containsExactly(blocked, other);
			assertThat(taskRows(blockedDevice)).hasSize(1);
			assertThat(taskRows(otherDevice)).isEmpty();

			// 첫 작업의 잠금을 푼 뒤 두 실행을 합쳐도 기기마다 한 번만 호출됐는지 확인한다.
			resume.countDown();
			first.get(TIMEOUT, SECONDS);
			assertThat(sender.sentTokens()).containsExactly(blocked, other);
			assertThat(taskRows(blockedDevice)).isEmpty();
		} finally {
			resume.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	@DisplayName("발송 도중 들어온 계정 전환이나 로그아웃은 기기 잠금 뒤 교착 없이 끝난다")
	void serializesDeviceChangesWithActiveSend(boolean transfersDevice) throws Exception {
		String token = "push-device-change-race";
		long originalDevice = addDevice(recipient, token);
		long notificationId = addNotification();
		addTask(notificationId, originalDevice, NOW);
		// 발송이 끝난 뒤 소유자가 바뀌면 이전 회원의 예약 작업도 제거돼야 한다.
		long laterNotification = addNotification();
		LocalDateTime laterDue = NOW.plusHours(1);
		addTask(laterNotification, originalDevice, laterDue);
		User requester = transfersDevice ? owner : recipient;
		String authorization = "Bearer " + members.login(requester.getKakaoId()).accessToken();
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		blockSend(token, entered, resume);
		var workers = Executors.newFixedThreadPool(2);
		try {
			// 발송이 시작된 뒤 실제 등록 또는 로그아웃 HTTP 요청을 보내 기기 행 잠금 대기를 확인한다.
			var sending = workers.submit(delivery::retryDueTasks);
			assertThat(entered.await(TIMEOUT, SECONDS)).as("기기 잠금 후 발송 진입").isTrue();
			var changing = workers.submit(() -> {
				var request = transfersDevice
						? put("/api/v1/users/me/tokens").contentType(MediaType.APPLICATION_JSON)
								.content("{\"token\":\"" + token + "\"}")
						: post("/api/v1/auth/logout");
				mvc.perform(request.header(HttpHeaders.AUTHORIZATION, authorization)).andExpect(status().isOk());
				return null;
			});
			await().atMost(TIMEOUT, SECONDS).until(this::isWaitingForDeviceLock);
			assertThat(changing.isDone()).isFalse();

			// 발송 트랜잭션이 끝난 뒤 변경 요청만 적용되고 알림 자체는 남는다.
			resume.countDown();
			sending.get(TIMEOUT, SECONDS);
			changing.get(TIMEOUT, SECONDS);
			assertThat(sender.sentTokens()).containsExactly(token);
			assertThat(taskRows(originalDevice)).isEmpty();
			assertThat(deviceIds(recipient)).isEmpty();
			if (transfersDevice) {
				assertThat(deviceIds(owner)).containsExactly(originalDevice);

				// 예약 시각이 지나도 새 소유자에게 이전 회원의 알림을 보내지 않는다.
				setTime(laterDue);
				delivery.retryDueTasks();
				assertThat(sender.sentTokens()).containsExactly(token);
			} else {
				assertThat(deviceIds(owner)).isEmpty();
			}
			assertThat(notificationIds()).containsExactly(notificationId, laterNotification);
		} finally {
			resume.countDown();
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
	}

	private boolean isWaitingForDeviceLock() {
		// 별도 연결에서 MySQL의 락 대기를 조회해 요청 스레드가 진입했다는 신호만으로 통과하지 않게 한다.
		// performance_schema 락 정보는 일반 계정이 읽을 수 없어 root 연결로 조회한다.
		return MySqlRootJdbc.of(connectionDetails).queryForObject("""
				SELECT COUNT(*)
				FROM performance_schema.data_lock_waits w
				JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
				WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'push_devices'
				""", Integer.class) > 0;
	}

	private void notifyRecipient() {
		notifications.notifyRental(recipient, rental, NotificationType.ACCEPTED);
	}

	private void commitNotification() {
		transaction.executeWithoutResult(status -> notifyRecipient());
	}

	private List<Long> notificationIds() {
		return jdbc.queryForList("SELECT id FROM notifications WHERE user_id = ? AND rental_id = ? ORDER BY id",
				Long.class, recipient.getId(), rentalId);
	}

	private long addDevice(User member, String token) {
		return insert("""
				INSERT INTO push_devices (user_id, token, last_registered_at, created_at, updated_at)
				VALUES (?, ?, NOW(6), NOW(6), NOW(6))
				""", member.getId(), token);
	}

	private List<Long> deviceIds(User member) {
		return jdbc.queryForList("SELECT id FROM push_devices WHERE user_id = ? ORDER BY id", Long.class, member.getId());
	}

	private long addNotification() {
		return insert("""
				INSERT INTO notifications (user_id, rental_id, type, created_at, updated_at)
				VALUES (?, ?, 'ACCEPTED', NOW(6), NOW(6))
				""", recipient.getId(), rentalId);
	}

	private long addTask(long notificationId, long deviceId, LocalDateTime due) {
		// 서버 재시작이나 이미 커밋된 작업을 재현할 때 커밋 콜백 없이 행만 넣는다.
		return insert("""
				INSERT INTO push_delivery_tasks
				    (notification_id, push_device_id, next_attempt_at, created_at, updated_at)
				VALUES (?, ?, ?, NOW(6), NOW(6))
				""", notificationId, deviceId, due);
	}

	private List<TaskRow> taskRows(long deviceId) {
		return jdbc.query("""
				SELECT id, attempt_count, next_attempt_at, stopped_at, last_error_code
				FROM push_delivery_tasks WHERE push_device_id = ? ORDER BY id
				""", (row, index) -> new TaskRow(row.getLong("id"), row.getInt("attempt_count"),
				row.getObject("next_attempt_at", LocalDateTime.class), row.getObject("stopped_at", LocalDateTime.class),
				row.getString("last_error_code")), deviceId);
	}

	private TaskRow onlyTask(long deviceId) {
		var tasks = taskRows(deviceId);
		assertThat(tasks).hasSize(1);
		return tasks.get(0);
	}

	private int countCommittedTasks(long deviceId) {
		// JdbcTemplate의 트랜잭션 연결과 별도로 읽어 아직 커밋하지 않은 행은 보이지 않게 한다.
		try (var connection = dataSource.getConnection();
				var statement = connection.prepareStatement("SELECT COUNT(*) FROM push_delivery_tasks WHERE push_device_id = ?")) {
			statement.setLong(1, deviceId);
			try (var rows = statement.executeQuery()) {
				rows.next();
				return rows.getInt(1);
			}
		} catch (SQLException exception) {
			throw new AssertionError(exception);
		}
	}

	private void blockSend(String token, CountDownLatch entered, CountDownLatch resume) {
		// 실제 발송이 느린 상황을 재현하면서 실패하더라도 스레드가 끝없이 대기하지 않게 한다.
		sender.onSend(token, message -> {
			entered.countDown();
			try {
				assertThat(resume.await(TIMEOUT * 2, SECONDS)).as("테스트 발송 재개").isTrue();
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new AssertionError(exception);
			}
			return new PushSendResult.Sent();
		});
	}

	private void awaitFirstDispatch() throws Exception {
		// 단일 발송 큐 마지막에 표시를 넣어 앞선 발송 트랜잭션의 종료까지 기다린다.
		var drained = new CompletableFuture<Void>();
		executor.execute(() -> drained.complete(null));
		drained.get(TIMEOUT, SECONDS);
	}

	private long insert(String sql, Object... args) {
		var keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int index = 0; index < args.length; index++) {
				statement.setObject(index + 1, args[index]);
			}
			return statement;
		}, keys);
		return keys.getKey().longValue();
	}

	private void setTime(LocalDateTime time) {
		testTime.set(time.atZone(ClockConfig.SEOUL).toInstant());
	}

	private record TaskRow(long id, int attempts, LocalDateTime nextAttemptAt, LocalDateTime stoppedAt, String errorCode) {
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class FixedTimeConfiguration {

		@Bean
		RecordingPushSender recordingPushSender() {
			return new RecordingPushSender();
		}

		@Bean
		AtomicReference<Instant> pushTestTime() {
			return new AtomicReference<>(NOW.atZone(ClockConfig.SEOUL).toInstant());
		}

		@Bean
		@Primary
		Clock pushTestClock(AtomicReference<Instant> pushTestTime) {
			// 주기마다 테스트가 정한 시점으로 옮기되 두 호출 사이에는 시각을 고정한다.
			InstantSource source = pushTestTime::get;
			return source.withZone(ClockConfig.SEOUL);
		}
	}
}
