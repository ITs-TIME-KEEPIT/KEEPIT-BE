package com.keepit.image.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingCreateRequest;
import com.keepit.clothing.dto.ClothingPhotoRequest;
import com.keepit.clothing.dto.MeasurementRequest;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.service.ClothingService;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.s3.FileUploader;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import com.keepit.image.scheduler.UnlinkedImageCleanupScheduler;
import com.keepit.region.entity.Region;
import com.keepit.user.entity.User;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 미연결 사진 정리(#72)를 실제 MySQL로 확인한다.
 *
 * <p>묶음마다 커밋한 뒤 파일을 지우는 순서를 봐야 해서 @DataJpaTest(테스트 전체가 한 트랜잭션) 대신 @SpringBootTest를 쓴다.
 * 같은 설정의 다른 테스트와 DB를 공유하므로 고정 시각을 2020년으로 두어 이 테스트가 만든 이미지만 정리 대상이 되게 하고,
 * 끝나면 이 테스트가 만든 행만 id로 지운다. 서비스는 묶음 크기·파일 저장소를 바꾸려고 직접 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class UnlinkedImageCleanupServiceTest {

	/** 실행 시각 2020-01-10 04:00(KST) → 기준 시각 2020-01-09 04:00. 다른 테스트의 이미지(2026년 등)는 대상이 아니다. */
	private static final LocalDateTime NOW = LocalDateTime.of(2020, 1, 10, 4, 0);
	private static final LocalDateTime CUTOFF = NOW.minusHours(24);
	private static final Clock CLOCK = Clock.fixed(NOW.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);

	@Autowired
	private ImageRepository imageRepository;
	@Autowired
	private ClothingService clothingService;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private TransactionTemplate transactionTemplate;
	@Autowired
	private EntityManager em;
	@Autowired
	private JdbcTemplate jdbcTemplate;
	@Autowired
	private List<ScheduledTaskHolder> scheduledTaskHolders;
	@Autowired
	private Environment environment;

	private final RecordingFileUploader fileUploader = new RecordingFileUploader();
	private final List<Long> imageIds = new ArrayList<>();
	private final List<Long> clothingIds = new ArrayList<>();
	private Long ownerId;
	private Long borrowerId;
	private Integer regionId;

	@BeforeEach
	void setUp() {
		transactionTemplate.executeWithoutResult(status -> {
			User owner = User.builder().kakaoId("k-cleanup-owner").nickname("정리주인").build();
			User borrower = User.builder().kakaoId("k-cleanup-borrower").nickname("정리대여자").build();
			Region region = Region.builder().sido("테스트").sigungu("정리구").open(true).build();
			em.persist(owner);
			em.persist(borrower);
			em.persist(region);
			ownerId = owner.getId();
			borrowerId = borrower.getId();
			regionId = region.getId();
		});
	}

	/** 이 테스트가 만든 행만 id로 지운다(외래 키 순서: 옷 사진·컬러·기간 → 옷 → 이미지 → 지역·사용자). */
	@AfterEach
	void cleanUp() {
		for (Long clothingId : clothingIds) {
			jdbcTemplate.update("delete from clothing_photos where clothing_id = ?", clothingId);
			jdbcTemplate.update("delete from clothing_colors where clothing_id = ?", clothingId);
			jdbcTemplate.update("delete from clothing_unavailable_periods where clothing_id = ?", clothingId);
			jdbcTemplate.update("delete from clothes where id = ?", clothingId);
		}
		for (Long imageId : imageIds) {
			jdbcTemplate.update("delete from images where id = ?", imageId);
		}
		jdbcTemplate.update("delete from regions where id = ?", regionId);
		jdbcTemplate.update("delete from users where id in (?, ?)", ownerId, borrowerId);
	}

	@Test
	@DisplayName("기준 시각(24시간 전)보다 이른 미연결 이미지만 지우고, 정확히 24시간 된 이미지와 그 뒤 이미지는 남긴다")
	void 유예_24시간_경계() {
		Image expired = upload(ownerId, CUTOFF.minusSeconds(1));
		Image exactly = upload(ownerId, CUTOFF);
		Image recent = upload(ownerId, CUTOFF.plusSeconds(1));

		UnlinkedImageCleanupService.Result result = service().cleanUp();

		assertThat(result.deletedCount()).isEqualTo(1);
		assertThat(result.fileFailureCount()).isZero();
		assertThat(exists(expired)).isFalse();
		assertThat(exists(exactly)).isTrue();
		assertThat(exists(recent)).isTrue();
		assertThat(fileUploader.deletedKeys).containsExactly(expired.getImageKey());
	}

	@Test
	@DisplayName("옷 등록으로 연결된 이미지는 오래돼도 지우지 않는다")
	void 옷에_연결된_이미지는_남긴다() {
		List<Image> photos = List.of(upload(ownerId, CUTOFF.minusDays(3)), upload(ownerId, CUTOFF.minusDays(3)),
				upload(ownerId, CUTOFF.minusDays(3)));
		Image unlinked = upload(ownerId, CUTOFF.minusDays(3));
		clothingIds.add(clothingService.register(ownerId, clothingRequest(photos)));

		UnlinkedImageCleanupService.Result result = service().cleanUp();

		assertThat(result.deletedCount()).isEqualTo(1);
		assertThat(photos).allMatch(this::exists);
		assertThat(exists(unlinked)).isFalse();
		assertThat(fileUploader.deletedKeys).containsExactly(unlinked.getImageKey());
	}

	@Test
	@DisplayName("거래 체크포인트 사진으로 연결된 이미지(대여자가 올려 link한 이미지)는 오래돼도 지우지 않는다")
	void 거래에_연결된_이미지는_남긴다() {
		Image checkpoint = upload(borrowerId, CUTOFF.minusDays(3));
		Image unlinked = upload(borrowerId, CUTOFF.minusDays(3));
		// 체크포인트 사진 저장(RentalCheckpointService)과 같은 연결 호출: 찍은 사람 본인의 미연결 이미지를 연결
		int linked = transactionTemplate.execute(status ->
				imageRepository.link(List.of(checkpoint.getId()), borrowerId, LocalDateTime.of(2020, 1, 5, 12, 0)));
		assertThat(linked).isEqualTo(1);

		UnlinkedImageCleanupService.Result result = service().cleanUp();

		assertThat(result.deletedCount()).isEqualTo(1);
		assertThat(exists(checkpoint)).isTrue();
		assertThat(exists(unlinked)).isFalse();
	}

	@Test
	@DisplayName("파일 삭제가 실패해도 DB 행은 지워지고, 나머지 파일 삭제는 계속하며, 실패는 로그와 개수로 남긴다")
	void 파일_삭제_실패(CapturedOutput output) {
		Image failing = upload(ownerId, CUTOFF.minusHours(1));
		Image ok = upload(ownerId, CUTOFF.minusHours(1));
		fileUploader.failingKeys.add(failing.getImageKey());

		UnlinkedImageCleanupService.Result result = service().cleanUp();

		assertThat(result.deletedCount()).isEqualTo(2);
		assertThat(result.fileFailureCount()).isEqualTo(1);
		assertThat(exists(failing)).isFalse();
		assertThat(exists(ok)).isFalse();
		assertThat(fileUploader.deletedKeys).containsExactly(ok.getImageKey());
		assertThat(output).contains("미연결 이미지 파일 삭제 실패(DB 행은 삭제됨): key=" + failing.getImageKey());
	}

	@Test
	@DisplayName("커밋이 실패하면 행은 그대로 남고 파일도 지우지 않는다")
	void 커밋_실패_시_파일을_지우지_않는다() {
		Image expired = upload(ownerId, CUTOFF.minusHours(1));
		UnlinkedImageCleanupService failingCommit = new UnlinkedImageCleanupService(imageRepository, fileUploader,
				new CommitFailingTransactionManager(transactionManager), CLOCK, 500, 20);

		assertThatThrownBy(failingCommit::cleanUp).isInstanceOf(TransactionSystemException.class);

		assertThat(exists(expired)).isTrue();
		assertThat(fileUploader.deletedKeys).isEmpty();
	}

	@Test
	@DisplayName("묶음 크기만큼 나눠 지우고, 최대 묶음 수에서 멈춘 뒤 남은 대상은 다음 실행에서 지운다")
	void 묶음_반복과_최대_묶음_수() {
		for (int i = 0; i < 5; i++) {
			upload(ownerId, CUTOFF.minusMinutes(10 + i));
		}
		UnlinkedImageCleanupService small = new UnlinkedImageCleanupService(imageRepository, fileUploader,
				transactionManager, CLOCK, 2, 2);

		UnlinkedImageCleanupService.Result first = small.cleanUp();
		UnlinkedImageCleanupService.Result second = small.cleanUp();

		assertThat(first.deletedCount()).isEqualTo(4);
		assertThat(first.batchCount()).isEqualTo(2);
		assertThat(second.deletedCount()).isEqualTo(1);
		assertThat(second.batchCount()).isEqualTo(1);
		assertThat(imageIds).noneMatch(id -> imageRepository.existsById(id));
		assertThat(fileUploader.deletedKeys).hasSize(5);
	}

	@Test
	@DisplayName("대상이 없으면 아무것도 지우지 않고 한 묶음만 확인한다")
	void 대상_없음() {
		Image recent = upload(ownerId, NOW.minusHours(1));

		UnlinkedImageCleanupService.Result result = service().cleanUp();

		assertThat(result).isEqualTo(new UnlinkedImageCleanupService.Result(0, 0, 1));
		assertThat(exists(recent)).isTrue();
		assertThat(fileUploader.deletedKeys).isEmpty();
	}

	@Test
	@DisplayName("테스트 설정(cleanup-cron \"-\")에서는 정리 스케줄이 등록되지 않는다")
	void 테스트에서는_스케줄이_꺼져_있다() {
		// 스케줄링은 켜져 있고(@EnableScheduling), 정리 작업만 "-"로 빠져 있어야 한다
		assertThat(environment.getProperty("keepit.image.cleanup-cron")).isEqualTo("-");
		assertThat(scheduledTaskHolders).isNotEmpty();
		assertThat(scheduledTaskHolders.stream().flatMap(holder -> holder.getScheduledTasks().stream()))
				.noneMatch(task -> task.toString().contains(UnlinkedImageCleanupScheduler.class.getSimpleName()));
	}

	private UnlinkedImageCleanupService service() {
		return new UnlinkedImageCleanupService(imageRepository, fileUploader, transactionManager, CLOCK, 500, 20);
	}

	/** 지정한 시각에 업로드된 미연결 이미지를 만든다. 키는 다른 테스트와 겹치지 않게 UUID로 만든다. */
	private Image upload(Long uploaderId, LocalDateTime receivedAt) {
		Image image = transactionTemplate.execute(status -> {
			Image saved = Image.builder()
					.uploader(em.getReference(User.class, uploaderId))
					.imageKey("clothes/cleanup-" + UUID.randomUUID() + ".jpg")
					.serverReceivedAt(receivedAt)
					.build();
			em.persist(saved);
			return saved;
		});
		imageIds.add(image.getId());
		return image;
	}

	private boolean exists(Image image) {
		return imageRepository.existsById(image.getId());
	}

	private ClothingCreateRequest clothingRequest(List<Image> photos) {
		return new ClothingCreateRequest("정리 확인 셔츠", null, ClothingCategory.TOP, ClothingSize.M, List.of(Color.NAVY),
				new MeasurementRequest(new BigDecimal("60.0"), null, null, null, null, null, null, null),
				false, null, regionId, 10000, false, null, LaundryBy.BORROWER, null, null,
				List.of(new ClothingPhotoRequest(photos.get(0).getId(), PhotoPart.FRONT, 0, null),
						new ClothingPhotoRequest(photos.get(1).getId(), PhotoPart.BACK, 1, null),
						new ClothingPhotoRequest(photos.get(2).getId(), PhotoPart.LABEL, 2, null)));
	}

	/** 지운 키를 기록하고, 지정한 키는 삭제 실패를 흉내 내는 저장소. */
	static class RecordingFileUploader implements FileUploader {

		final List<String> deletedKeys = new ArrayList<>();
		final Set<String> failingKeys = new HashSet<>();

		@Override
		public String upload(MultipartFile file, String directory) {
			throw new UnsupportedOperationException();
		}

		@Override
		public String getUrl(String key) {
			return "/test/" + key;
		}

		@Override
		public void delete(String key) {
			if (failingKeys.contains(key)) {
				throw new IllegalStateException("삭제 실패 가정: " + key);
			}
			deletedKeys.add(key);
		}

	}

	/** 커밋 대신 롤백하고 예외를 던져, 커밋 실패를 흉내 내는 트랜잭션 매니저. */
	private record CommitFailingTransactionManager(PlatformTransactionManager delegate)
			implements PlatformTransactionManager {

		@Override
		public TransactionStatus getTransaction(TransactionDefinition definition) {
			return delegate.getTransaction(definition);
		}

		@Override
		public void commit(TransactionStatus status) {
			delegate.rollback(status);
			throw new TransactionSystemException("커밋 실패 가정");
		}

		@Override
		public void rollback(TransactionStatus status) {
			delegate.rollback(status);
		}

	}

}
