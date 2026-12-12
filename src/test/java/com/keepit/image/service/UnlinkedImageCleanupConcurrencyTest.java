package com.keepit.image.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.global.config.ClockConfig;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import com.keepit.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 미연결 사진 정리(#72)와 사진 연결(ImageRepository.link, 옷 등록·체크포인트 저장이 쓰는 호출)이
 * 같은 이미지에 동시에 일어날 때, 실제 MySQL 행 잠금으로 한쪽만 성공하는지 확인한다.
 *
 * <p>스레드마다 별도 트랜잭션이 필요해서 @SpringBootTest를 쓰고, 끝나면 이 테스트가 만든 행만 id로 지운다.
 * 고정 시각을 2020년으로 두어 다른 테스트의 이미지는 정리 대상이 되지 않게 한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class UnlinkedImageCleanupConcurrencyTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2020, 1, 10, 4, 0);
	private static final LocalDateTime EXPIRED = NOW.minusDays(2);
	private static final Clock CLOCK = Clock.fixed(NOW.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);
	/** 먼저 잠근 쪽이 커밋하지 않고 기다리는 시간. 그 사이 다른 쪽이 잠금에서 기다리게 된다. */
	private static final long HOLD_MILLIS = 300;

	@Autowired
	private ImageRepository imageRepository;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private TransactionTemplate transactionTemplate;
	@Autowired
	private EntityManager em;
	@Autowired
	private JdbcTemplate jdbcTemplate;

	private final UnlinkedImageCleanupServiceTest.RecordingFileUploader fileUploader =
			new UnlinkedImageCleanupServiceTest.RecordingFileUploader();
	private final List<Long> imageIds = new ArrayList<>();
	private final ExecutorService executor = Executors.newFixedThreadPool(2);
	private UnlinkedImageCleanupService cleanupService;
	private TransactionTemplate readCommitted;
	private Long uploaderId;

	@BeforeEach
	void setUp() {
		cleanupService = new UnlinkedImageCleanupService(imageRepository, fileUploader, transactionManager, CLOCK,
				500, 20);
		// 정리 서비스와 같은 격리 수준의 트랜잭션(정리가 먼저 잠그는 경우를 단계별로 재현할 때 쓴다)
		readCommitted = new TransactionTemplate(transactionManager);
		readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		uploaderId = transactionTemplate.execute(status -> {
			User uploader = User.builder().kakaoId("k-cleanup-race").nickname("동시정리").build();
			em.persist(uploader);
			return uploader.getId();
		});
	}

	@AfterEach
	void cleanUp() {
		executor.shutdownNow();
		for (Long imageId : imageIds) {
			jdbcTemplate.update("delete from images where id = ?", imageId);
		}
		jdbcTemplate.update("delete from users where id = ?", uploaderId);
	}

	@Test
	@DisplayName("연결이 먼저 행을 잠그면 정리는 커밋을 기다린 뒤 연결된 이미지를 지우지 않는다")
	void 연결이_먼저_잠그면_정리는_건너뛴다() throws Exception {
		Image image = upload();
		CountDownLatch linkedNotCommitted = new CountDownLatch(1);

		// 연결: 행을 갱신(잠금)한 뒤 커밋하지 않고 잠시 들고 있는다
		Future<Integer> link = executor.submit(() -> transactionTemplate.execute(status -> {
			int linked = imageRepository.link(List.of(image.getId()), uploaderId, NOW);
			linkedNotCommitted.countDown();
			sleep(HOLD_MILLIS);
			return linked;
		}));
		assertThat(linkedNotCommitted.await(5, TimeUnit.SECONDS)).isTrue();

		// 정리: 같은 행의 잠금을 기다렸다가, 커밋된 최신 값(연결됨)을 읽어 대상에서 뺀다
		UnlinkedImageCleanupService.Result result = cleanupService.cleanUp();

		assertThat(link.get(5, TimeUnit.SECONDS)).isEqualTo(1);
		assertThat(result.deletedCount()).isZero();
		assertThat(imageRepository.findById(image.getId())).get().matches(Image::isLinked);
		assertThat(fileUploader.deletedKeys).isEmpty();
	}

	@Test
	@DisplayName("정리가 먼저 행을 잠그면 연결은 커밋을 기다린 뒤 0건을 연결한다(호출한 쪽이 사용 불가 오류로 처리)")
	void 정리가_먼저_잠그면_연결은_실패한다() throws Exception {
		Image image = upload();
		CountDownLatch lockedNotCommitted = new CountDownLatch(1);

		// 정리: 서비스와 같은 순서(잠금 조회 → 삭제)로 행을 지운 뒤 커밋하지 않고 잠시 들고 있는다
		Future<Integer> cleanup = executor.submit(() -> readCommitted.execute(status -> {
			List<Image> targets = imageRepository.findUnlinkedReceivedBefore(NOW.minusHours(24), PageRequest.of(0, 500));
			lockedNotCommitted.countDown();
			sleep(HOLD_MILLIS);
			return imageRepository.deleteUnlinkedByIds(targets.stream().map(Image::getId).toList());
		}));
		assertThat(lockedNotCommitted.await(5, TimeUnit.SECONDS)).isTrue();

		// 연결: 같은 행의 잠금을 기다렸다가, 지워진 행이라 0건을 갱신한다
		Integer linked = transactionTemplate.execute(status ->
				imageRepository.link(List.of(image.getId()), uploaderId, NOW));

		assertThat(cleanup.get(5, TimeUnit.SECONDS)).isEqualTo(1);
		assertThat(linked).isZero();
		assertThat(imageRepository.existsById(image.getId())).isFalse();
	}

	@Test
	@DisplayName("정리와 연결을 동시에 여러 번 실행해도, 연결에 성공한 이미지는 지워지지 않고 지워진 이미지는 연결되지 않는다")
	void 동시_실행_반복() throws Exception {
		for (int round = 0; round < 10; round++) {
			Image image = upload();
			CountDownLatch start = new CountDownLatch(1);

			// 두 작업을 같은 시점에 출발시킨다
			Future<UnlinkedImageCleanupService.Result> cleanup = executor.submit(() -> {
				start.await();
				return cleanupService.cleanUp();
			});
			Future<Integer> link = executor.submit(() -> {
				start.await();
				return transactionTemplate.execute(status ->
						imageRepository.link(List.of(image.getId()), uploaderId, NOW));
			});
			start.countDown();

			int linked = link.get(10, TimeUnit.SECONDS);
			int deleted = cleanup.get(10, TimeUnit.SECONDS).deletedCount();
			boolean exists = imageRepository.existsById(image.getId());

			// 둘 중 정확히 하나만 성공한다: 연결 성공 → 행이 남고 파일도 남음 / 정리 성공 → 행·파일 삭제
			assertThat(linked + deleted).as("round %d", round).isEqualTo(1);
			assertThat(exists).as("round %d", round).isEqualTo(linked == 1);
			assertThat(fileUploader.deletedKeys.contains(image.getImageKey())).as("round %d", round)
					.isEqualTo(deleted == 1);
		}
	}

	private Image upload() {
		Image image = transactionTemplate.execute(status -> {
			Image saved = Image.builder()
					.uploader(em.getReference(User.class, uploaderId))
					.imageKey("clothes/cleanup-race-" + UUID.randomUUID() + ".jpg")
					.serverReceivedAt(EXPIRED)
					.build();
			em.persist(saved);
			return saved;
		});
		imageIds.add(image.getId());
		return image;
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(exception);
		}
	}

}
