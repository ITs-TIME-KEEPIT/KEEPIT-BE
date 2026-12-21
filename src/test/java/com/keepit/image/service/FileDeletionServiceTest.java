package com.keepit.image.service;

import static com.keepit.image.FileDeletionTestSupport.awaitFileDeletions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.keepit.TestcontainersConfiguration;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.image.entity.FileDeletionTask;
import com.keepit.image.repository.FileDeletionTaskRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 테스트 전체를 트랜잭션으로 감싸지 않고 실제 커밋과 롤백 전후의 파일과 작업 행을 비교한다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class FileDeletionServiceTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2020, 1, 10, 4, 0);
	private static final Path IMAGE_DIRECTORY = Path.of("build", "local-images");

	@Autowired private FileDeletionService fileDeletionService;
	@Autowired @Qualifier("fileDeletionExecutor") private Executor fileDeletionExecutor;
	@Autowired private FileDeletionTaskRepository tasks;
	@Autowired private PlatformTransactionManager transactionManager;
	@Autowired private TransactionTemplate transaction;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private DataSource dataSource;
	@MockitoSpyBean private LocalFileUploader uploader;

	private final List<String> keys = new ArrayList<>();

	@AfterEach
	void cleanUpAndCheckLogs(CapturedOutput output) throws IOException {
		// 검증이 도중에 실패해도 삭제 스레드가 파일 정리나 다음 테스트의 스파이와 경합하지 않게 한다.
		awaitFileDeletions(fileDeletionExecutor);

		// 다른 테스트 파일은 건드리지 않고 이번 테스트에서 생성한 키만 정리한다.
		for (String key : keys) {
			jdbc.update("DELETE FROM file_deletion_tasks WHERE image_key = ?", key);
			Files.deleteIfExists(IMAGE_DIRECTORY.resolve(key));
		}

		// 저장소 예외에도 키를 넣어 예외 메시지나 스택을 통한 누출까지 확인한다.
		for (String key : keys) {
			assertThat(output.getAll()).doesNotContain(key, Path.of(key).getFileName().toString());
		}
	}

	@Test
	@DisplayName("삭제 작업은 원래 트랜잭션에 등록되고 롤백하면 작업만 사라진다")
	void rollbackKeepsFileAndDiscardsTask() {
		String key = upload();
		transaction.executeWithoutResult(status -> {
			// 롤백 전에 작업이 실제로 저장돼 있어야 등록을 생략한 구현을 걸러낼 수 있다.
			serviceAt(NOW).register(List.of(key));
			assertThat(task(key).getAttemptCount()).isZero();
			assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
			verify(uploader, never()).delete(key);
			status.setRollbackOnly();
		});

		// 롤백 후에는 예약도 남지 않고 나중에 재시도를 실행해도 원본 파일을 보존한다.
		awaitFileDeletions(fileDeletionExecutor);
		assertNoTask(key);
		serviceAt(NOW.plusDays(1)).retryDueTasks();
		assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
		verify(uploader, never()).delete(key);
	}

	@Test
	@DisplayName("커밋된 작업이 다른 연결에 보인 뒤 파일을 한 번 지우고 작업 행도 삭제한다")
	void deletesOnlyAfterCommitAndRemovesSuccessfulTask() {
		String key = upload();
		// 삭제가 호출되는 순간 별도 연결에서 작업을 읽어 커밋 직전 호출과 구분한다.
		doAnswer(invocation -> {
			try (var connection = dataSource.getConnection();
					var statement = connection.prepareStatement("SELECT id FROM file_deletion_tasks WHERE image_key = ?")) {
				statement.setString(1, key);
				try (var rows = statement.executeQuery()) {
					assertThat(rows.next()).isTrue();
				}
			}
			return invocation.callRealMethod();
		}).when(uploader).delete(key);

		// 커밋 직전에는 파일과 아직 실행하지 않은 작업이 모두 남아 있다.
		transaction.executeWithoutResult(status -> {
			serviceAt(NOW).register(List.of(key));
			assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
			assertThat(task(key).getNextAttemptAt()).isEqualTo(NOW);
			verify(uploader, never()).delete(key);
		});

		// 스케줄러 도움 없이 비동기 첫 시도에서 두 정리가 모두 끝나야 한다.
		awaitFileDeletions(fileDeletionExecutor);
		verify(uploader).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
		assertNoTask(key);
	}

	@Test
	@DisplayName("커밋 후 첫 파일 삭제가 지연돼도 등록 요청은 삭제를 기다리지 않고 끝난다")
	void registrationReturnsWhileFirstDeletionIsBlocked() throws Exception {
		// 실제 파일 삭제 직전에 멈춰 요청이 먼저 끝나는지 확인한다.
		String key = upload();
		var deleting = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		doAnswer(invocation -> {
			deleting.countDown();
			assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
			return invocation.callRealMethod();
		}).when(uploader).delete(key);

		var executor = Executors.newSingleThreadExecutor();
		try {
			// 커밋 콜백까지 반환해야 요청 스레드가 원래 트랜잭션의 연결을 반납할 수 있다.
			var request = executor.submit(() -> transaction.executeWithoutResult(status ->
					fileDeletionService.register(List.of(key))));
			assertThat(deleting.await(10, TimeUnit.SECONDS)).as("첫 파일 삭제 진입").isTrue();
			request.get(3, TimeUnit.SECONDS);
			assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();

			// 스케줄러를 호출하지 않아도 첫 시도에서 파일과 작업 행이 모두 사라져야 한다.
			release.countDown();
			await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
				assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
				assertNoTask(key);
			});
		} finally {
			// 요청이 시간 안에 끝나지 않아도 삭제를 풀고 요청 스레드를 정리한다.
			release.countDown();
			executor.shutdown();
			if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
				executor.shutdownNow();
			}
		}
	}

	@Test
	@DisplayName("첫 삭제 실행이 거절돼도 등록은 성공하고 다음 재시도에서 파일과 작업을 지운다")
	void retriesCommittedTaskAfterExecutorRejection(CapturedOutput output) {
		// 큐가 가득 찬 상황을 재현하고 예외에 담긴 파일 키가 로그에 노출되지 않는지 확인한다.
		String key = upload();
		var service = serviceAt(NOW, command -> {
			throw new RejectedExecutionException("거절된 파일 " + key);
		});
		assertThatCode(() -> transaction.executeWithoutResult(status -> service.register(List.of(key))))
				.doesNotThrowAnyException();
		assertThat(output.getAll()).contains("taskCount=1").doesNotContain("거절된 파일", key);

		// 거절은 삭제 실패로 세지 않으며 파일과 즉시 실행 가능한 작업이 그대로 남아야 한다.
		verify(uploader, never()).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
		FileDeletionTask pending = task(key);
		assertThat(pending.getAttemptCount()).isZero();
		assertThat(pending.getNextAttemptAt()).isEqualTo(NOW);
		assertThat(pending.getStoppedAt()).isNull();

		// 스케줄러 경로는 거절한 실행기에 의존하지 않고 동기로 처리한다.
		service.retryDueTasks();
		verify(uploader).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
		assertNoTask(key);
	}

	@Test
	@DisplayName("실패한 파일만 남겨 두고 10분 뒤 재시도에 성공하면 파일과 작업을 지운다")
	void retriesOnlyFailedFileWhenDue() {
		String failing = upload();
		String other = upload();
		// 첫 파일의 첫 삭제만 실패시키고 다음 호출부터는 실제 파일을 지운다.
		doThrow(storageFailure(failing)).doCallRealMethod().when(uploader).delete(failing);
		commitDeletion(failing, other);

		// 커밋은 성공하고 다른 파일의 삭제도 끝나야 한다.
		assertThat(IMAGE_DIRECTORY.resolve(failing)).isRegularFile();
		assertThat(IMAGE_DIRECTORY.resolve(other)).doesNotExist();
		assertNoTask(other);
		FileDeletionTask pending = task(failing);
		assertThat(pending.getAttemptCount()).isOne();
		assertThat(pending.getNextAttemptAt()).isEqualTo(NOW.plusMinutes(10));
		assertThat(pending.getStoppedAt()).isNull();

		// 기한 직전에는 건너뛰고 정각부터 다시 지운다.
		serviceAt(NOW.plusMinutes(10).minusSeconds(1)).retryDueTasks();
		verify(uploader).delete(failing);
		serviceAt(NOW.plusMinutes(10)).retryDueTasks();
		verify(uploader, times(2)).delete(failing);
		verify(uploader).delete(other);
		assertThat(IMAGE_DIRECTORY.resolve(failing)).doesNotExist();
		assertNoTask(failing);
	}

	@Test
	@DisplayName("10·20·40·80분 간격으로 재시도하고 5회째 실패하면 중단 시각과 작업 ID·건수만 남긴다")
	void stopsAtFifthFailureAndSkipsStoppedTask(CapturedOutput output) {
		String key = upload();
		doThrow(storageFailure(key)).when(uploader).delete(key);
		commitDeletion(key);
		Long taskId = task(key).getId();

		// 최초 커밋을 기준으로 각 시도의 절대 시각을 정해 간격과 횟수를 독립적으로 확인한다.
		List<Integer> dueMinutes = List.of(10, 30, 70, 150);
		int beforeLastAttempt = 0;
		for (int index = 0; index < dueMinutes.size(); index++) {
			LocalDateTime due = NOW.plusMinutes(dueMinutes.get(index));
			FileDeletionTask pending = task(key);
			assertThat(pending.getId()).isEqualTo(taskId);
			assertThat(pending.getAttemptCount()).isEqualTo(index + 1);
			assertThat(pending.getNextAttemptAt()).isEqualTo(due);
			assertThat(pending.getStoppedAt()).isNull();

			// 매번 예정 시각 전에 실행해도 횟수가 늘지 않아야 한다.
			serviceAt(due.minusSeconds(1)).retryDueTasks();
			verify(uploader, times(index + 1)).delete(key);
			beforeLastAttempt = output.getAll().length();
			serviceAt(due).retryDueTasks();
		}

		// 마지막 실패는 작업을 보존하고 중단된 작업의 식별자와 건수를 한 에러 로그에 남긴다.
		FileDeletionTask stopped = task(key);
		assertThat(stopped.getAttemptCount()).isEqualTo(5);
		assertThat(stopped.getStoppedAt()).isEqualTo(NOW.plusMinutes(150));
		assertThat(output.getAll().substring(beforeLastAttempt).lines().toList())
				.anySatisfy(line -> assertThat(line).contains("ERROR", "taskId=" + taskId, "stoppedCount=1"));

		// 기한이 충분히 지나도 중단된 작업은 다시 시도하지 않는다.
		serviceAt(NOW.plusDays(1)).retryDueTasks();
		verify(uploader, times(5)).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
		assertThat(task(key).getStoppedAt()).isEqualTo(stopped.getStoppedAt());
	}

	@Test
	@DisplayName("운영자가 중단 상태와 횟수를 초기화하면 다음 실행에서 삭제를 재개한다")
	void resumesAfterManualReset() {
		// 재시도 시각이 이미 지났어도 중단된 작업은 저장소를 호출하지 않는다.
		String key = upload();
		Long id = savePending(key, NOW.minusHours(1));
		jdbc.update("UPDATE file_deletion_tasks SET attempt_count = 5, stopped_at = ? WHERE id = ?", NOW, id);
		serviceAt(NOW).retryDueTasks();
		verify(uploader, never()).delete(key);

		// 운영자가 원인을 해결한 뒤 DB에서 세 값만 초기화하는 절차를 재현한다.
		jdbc.update("""
				UPDATE file_deletion_tasks SET attempt_count = 0, stopped_at = NULL, next_attempt_at = ? WHERE id = ?
				""", NOW, id);
		serviceAt(NOW).retryDueTasks();
		verify(uploader).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
		assertNoTask(key);
	}

	@Test
	@DisplayName("이미 지워진 파일은 성공으로 처리해 재시도 작업을 남기지 않는다")
	void missingFileCountsAsSuccess() throws IOException {
		// 파일 삭제 후 작업 행을 지우기 전에 파일이 이미 사라진 경우를 재현한다.
		String key = upload();
		Files.delete(IMAGE_DIRECTORY.resolve(key));
		commitDeletion(key);

		verify(uploader).delete(key);
		assertNoTask(key);
	}

	@Test
	@DisplayName("커밋 직후 서버가 종료돼 첫 시도를 놓친 작업도 다음 실행에서 지운다")
	void recoversCommittedTasksEvenWhenOneFileFails() {
		// 커밋 콜백 없이 저장한 두 작업 중 앞선 작업만 실패하도록 준비한다.
		String failing = upload();
		String other = upload();
		savePending(failing, NOW.minusMinutes(2));
		savePending(other, NOW.minusMinutes(1));
		doThrow(storageFailure(failing)).when(uploader).delete(failing);

		// 하나가 실패해도 뒤의 작업을 처리하고 실패한 작업은 현재 시각부터 10분 뒤로 미룬다.
		serviceAt(NOW).retryDueTasks();
		assertThat(task(failing).getAttemptCount()).isOne();
		assertThat(task(failing).getNextAttemptAt()).isEqualTo(NOW.plusMinutes(10));
		assertThat(IMAGE_DIRECTORY.resolve(failing)).isRegularFile();
		assertThat(IMAGE_DIRECTORY.resolve(other)).doesNotExist();
		assertNoTask(other);
	}

	@Test
	@DisplayName("두 재시도가 겹치면 먼저 삭제 중인 행을 기다리지 않고 건너뛰어 한 번만 지운다")
	void overlappingRetriesSkipTheInFlightDeletion() throws Exception {
		String key = upload();
		savePending(key, NOW);
		var deleting = new CompletableFuture<Void>();
		var release = new CountDownLatch(1);
		// 첫 실행이 파일을 잡은 채로 기다리는 동안 두 번째 실행을 끝까지 진행시킨다.
		doAnswer(invocation -> {
			deleting.complete(null);
			assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
			return invocation.callRealMethod();
		}).when(uploader).delete(key);

		var executor = Executors.newFixedThreadPool(2);
		try {
			// 첫 호출이 삭제 전에 실패한 경우에도 대기 시간 초과 대신 원래 실패를 보고한다.
			var first = CompletableFuture.runAsync(serviceAt(NOW)::retryDueTasks, executor);
			CompletableFuture.anyOf(first, deleting).get(10, TimeUnit.SECONDS);
			assertThat(deleting).isDone();
			var second = executor.submit(serviceAt(NOW)::retryDueTasks);
			second.get(10, TimeUnit.SECONDS);
			verify(uploader).delete(key);

			// 잠금을 해제한 뒤에도 같은 키로 두 번째 삭제가 없어야 한다.
			release.countDown();
			first.get(10, TimeUnit.SECONDS);
			verify(uploader).delete(key);
			assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
			assertNoTask(key);
		} finally {
			release.countDown();
			executor.shutdownNow();
			executor.awaitTermination(10, TimeUnit.SECONDS);
		}
	}

	@Test
	@DisplayName("다른 트랜잭션이 먼저 잠근 작업은 건너뛰고 다음 작업을 처리한다")
	void skipsLockedRowAndProcessesOtherDueTask() throws Exception {
		String locked = upload();
		String other = upload();
		Long lockedId = savePending(locked, NOW.minusMinutes(1));
		savePending(other, NOW);

		// 별도 연결에서 가장 이른 작업만 잠가 재시도가 행 잠금을 기다리는지 확인한다.
		var executor = Executors.newSingleThreadExecutor();
		try (var connection = dataSource.getConnection();
				var statement = connection.prepareStatement("SELECT id FROM file_deletion_tasks WHERE id = ? FOR UPDATE")) {
			connection.setAutoCommit(false);
			statement.setLong(1, lockedId);
			try (var rows = statement.executeQuery()) {
				assertThat(rows.next()).isTrue();
				executor.submit(serviceAt(NOW)::retryDueTasks).get(10, TimeUnit.SECONDS);

				// 잠금을 풀기 전에도 뒤의 파일과 작업 행은 이미 삭제돼 있어야 한다.
				verify(uploader, never()).delete(locked);
				assertThat(IMAGE_DIRECTORY.resolve(locked)).isRegularFile();
				assertThat(IMAGE_DIRECTORY.resolve(other)).doesNotExist();
				assertNoTask(other);
			} finally {
				connection.rollback();
			}
		} finally {
			executor.shutdownNow();
			executor.awaitTermination(10, TimeUnit.SECONDS);
		}

		// 잠금이 풀리면 건너뛴 작업도 다음 실행에서 한 번만 지운다.
		serviceAt(NOW).retryDueTasks();
		verify(uploader).delete(locked);
		assertThat(IMAGE_DIRECTORY.resolve(locked)).doesNotExist();
		assertNoTask(locked);
	}

	private FileDeletionService serviceAt(LocalDateTime now) {
		// 고정 시각을 쓰는 테스트도 실제 전용 실행기에서 첫 삭제를 처리한다.
		return serviceAt(now, fileDeletionExecutor);
	}

	private FileDeletionService serviceAt(LocalDateTime now, Executor executor) {
		// 실제로 기다리지 않고 서울 시간 기준의 각 실행 시각을 고정한다.
		Clock clock = Clock.fixed(now.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);
		return new FileDeletionService(tasks, uploader, transactionManager, clock, executor);
	}

	private String upload() {
		// 실제 로컬 저장소에 테스트마다 다른 파일을 만들고 정리할 키를 보관한다.
		var file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", new byte[] {1, 2, 3});
		String key = uploader.upload(file, "profiles");
		keys.add(key);
		return key;
	}

	private void commitDeletion(String... imageKeys) {
		// 비동기 첫 시도가 끝난 뒤에만 파일과 재시도 시각을 검증한다.
		transaction.executeWithoutResult(status -> serviceAt(NOW).register(List.of(imageKeys)));
		awaitFileDeletions(fileDeletionExecutor);
	}

	private Long savePending(String key, LocalDateTime due) {
		// 스케줄러가 처리할 커밋된 작업을 최초 삭제 콜백 없이 준비한다.
		return tasks.saveAndFlush(new FileDeletionTask(key, due)).getId();
	}

	private FileDeletionTask task(String key) {
		Long id = jdbc.queryForObject("SELECT id FROM file_deletion_tasks WHERE image_key = ?", Long.class, key);
		return tasks.findById(id).orElseThrow();
	}

	private void assertNoTask(String key) {
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM file_deletion_tasks WHERE image_key = ?",
				Integer.class, key)).isZero();
	}

	private IllegalStateException storageFailure(String key) {
		return new IllegalStateException("파일 저장소 삭제 실패: " + key);
	}
}
