package com.keepit.clothing.service;

import static com.keepit.image.FileDeletionTestSupport.awaitFileDeletions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 옷 삭제 시 사진 정리(#104)를 커밋·롤백까지 포함해 실제 MySQL과 로컬 파일 저장소로 확인한다.
 *
 * <p>파일은 커밋 뒤 별도 스레드에서 지워지므로 @DataJpaTest(테스트 전체가 한 트랜잭션) 대신 @SpringBootTest를 쓴다.
 * 같은 설정의 다른 테스트와 DB를 공유하므로 이 테스트가 만든 행·파일만 id·키로 지운다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ClothingDeletePhotoCleanupTest {

	private static final int MAPO = 14;
	private static final Path IMAGE_DIRECTORY = Path.of("build", "local-images");
	private static final LocalDateTime UPLOADED_AT = LocalDateTime.of(2026, 12, 6, 9, 0);

	@Autowired private ClothingManageService manageService;
	@Autowired private ImageRepository imageRepository;
	@Autowired @Qualifier("fileDeletionExecutor") private Executor fileDeletionExecutor;
	@Autowired private TransactionTemplate transaction;
	@Autowired private EntityManager em;
	@Autowired private JdbcTemplate jdbc;
	@MockitoSpyBean private LocalFileUploader uploader;

	private final List<String> keys = new ArrayList<>();
	private final List<Long> clothingIds = new ArrayList<>();
	private Long ownerId;
	private Long borrowerId;

	@BeforeEach
	void setUp() {
		// 다른 테스트와 겹치지 않는 카카오 id로 옷 주인과 대여자를 만든다
		String suffix = UUID.randomUUID().toString();
		transaction.executeWithoutResult(status -> {
			User owner = User.builder().kakaoId("k-photo-owner-" + suffix).nickname("사진주인").build();
			User borrower = User.builder().kakaoId("k-photo-borrower-" + suffix).nickname("사진대여자").build();
			em.persist(owner);
			em.persist(borrower);
			ownerId = owner.getId();
			borrowerId = borrower.getId();
		});
	}

	/** 이 테스트가 만든 행과 파일만 지운다(외래 키 순서: 신청·사진 → 옷 → 이미지·작업 → 사용자). */
	@AfterEach
	void cleanUp() throws IOException {
		// 커밋 뒤 삭제 스레드가 아직 돌고 있으면 정리와 겹치지 않게 기다린다
		awaitFileDeletions(fileDeletionExecutor);
		for (Long clothingId : clothingIds) {
			jdbc.update("delete from rentals where clothing_id = ?", clothingId);
			jdbc.update("delete from clothing_photos where clothing_id = ?", clothingId);
			jdbc.update("delete from clothes where id = ?", clothingId);
		}
		for (String key : keys) {
			jdbc.update("delete from images where image_key = ?", key);
			jdbc.update("delete from file_deletion_tasks where image_key = ?", key);
			Files.deleteIfExists(IMAGE_DIRECTORY.resolve(key));
		}
		jdbc.update("delete from users where id in (?, ?)", ownerId, borrowerId);
	}

	@Test
	@DisplayName("거래 이력이 없는 옷을 삭제하면 커밋 뒤 파일이 지워지고 삭제 작업 행도 남지 않는다")
	void 커밋_뒤_파일_삭제() throws IOException {
		Long clothingId = createClothing();
		String key = attachPhoto(clothingId);

		manageService.delete(ownerId, clothingId);

		// 첫 시도는 커밋 뒤 전용 스레드에서 실행되므로 끝날 때까지 기다린 뒤 확인한다
		awaitFileDeletions(fileDeletionExecutor);
		verify(uploader).delete(key);
		assertThat(IMAGE_DIRECTORY.resolve(key)).doesNotExist();
		assertThat(count("images", key)).isZero();
		assertThat(count("file_deletion_tasks", key)).isZero();
	}

	@Test
	@DisplayName("삭제 트랜잭션이 롤백되면 사진 행·이미지 행·파일이 모두 남고 삭제 작업도 생기지 않는다")
	void 롤백되면_파일_보존() throws IOException {
		Long clothingId = createClothing();
		String key = attachPhoto(clothingId);

		// 같은 트랜잭션 안에서 삭제한 뒤 커밋하지 않고 되돌린다
		transaction.executeWithoutResult(status -> {
			manageService.delete(ownerId, clothingId);
			status.setRollbackOnly();
		});

		awaitFileDeletions(fileDeletionExecutor);
		verify(uploader, never()).delete(anyString());
		assertThat(IMAGE_DIRECTORY.resolve(key)).isRegularFile();
		assertThat(count("images", key)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from clothing_photos where clothing_id = ?", Long.class,
				clothingId)).isEqualTo(1);
		assertThat(count("file_deletion_tasks", key)).isZero();
		assertThat(jdbc.queryForObject("select deleted_at is null from clothes where id = ?", Boolean.class,
				clothingId)).isTrue();
	}

	@Test
	@DisplayName("#72 정리와 겹치지 않는다: 보관한 옷 사진은 정리 대상이 아니고, 등록 중인 업로드는 삭제 뒤에도 정리 대상으로 남는다")
	void 미연결_정리와의_관계() throws IOException {
		// 신청을 받은 옷(사진 보관)과 같은 회원이 등록 중인 미연결 업로드
		Long clothingId = createClothing();
		String kept = attachPhoto(clothingId);
		persistRental(clothingId);
		String pending = persistImage(null);

		manageService.delete(ownerId, clothingId);
		awaitFileDeletions(fileDeletionExecutor);

		// 옷 삭제는 두 이미지 모두 건드리지 않는다
		verify(uploader, never()).delete(anyString());
		assertThat(count("images", kept)).isEqualTo(1);
		assertThat(count("images", pending)).isEqualTo(1);

		// #72 정리가 고르는 조건(미연결 + 기준 시각 이전)으로 보면 등록 중 업로드만 대상이다
		List<String> unlinked = transaction.execute(status -> imageRepository
				.findUnlinkedReceivedBefore(UPLOADED_AT.plusSeconds(1), PageRequest.of(0, 10_000)).stream()
				.map(Image::getImageKey)
				.toList());
		assertThat(unlinked).contains(pending).doesNotContain(kept);
	}

	private Long createClothing() {
		Long id = transaction.execute(status -> {
			Clothing clothing = Clothing.builder()
					.owner(em.getReference(User.class, ownerId)).region(em.find(Region.class, MAPO)).title("사진 정리 셔츠")
					.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
					.rentalFee(10000).deliveryAvailable(false)
					.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
					.build();
			em.persist(clothing);
			return clothing.getId();
		});
		clothingIds.add(id);
		return id;
	}

	/** 실제 파일·연결된 이미지 행·등록 사진 행을 만들고 키를 돌려준다. */
	private String attachPhoto(Long clothingId) throws IOException {
		String key = persistImage(UPLOADED_AT);
		transaction.executeWithoutResult(status -> em.persist(ClothingPhoto.builder()
				.clothing(em.getReference(Clothing.class, clothingId))
				.photoPart(PhotoPart.FRONT).imageKey(key).sortOrder(0).serverReceivedAt(UPLOADED_AT).build()));
		return key;
	}

	/** 옷 주인이 올린 이미지 행과 파일을 만든다. linkedAt이 null이면 아직 등록하지 않은 업로드다. */
	private String persistImage(LocalDateTime linkedAt) throws IOException {
		String key = "clothes/photo-cleanup-" + UUID.randomUUID() + ".jpg";
		keys.add(key);
		Path file = IMAGE_DIRECTORY.resolve(key);
		Files.createDirectories(file.getParent());
		Files.write(file, new byte[] {1, 2, 3});
		transaction.executeWithoutResult(status -> em.persist(Image.builder()
				.uploader(em.getReference(User.class, ownerId)).imageKey(key).serverReceivedAt(UPLOADED_AT).build()));
		if (linkedAt != null) {
			jdbc.update("update images set linked_at = ? where image_key = ?", linkedAt, key);
		}
		return key;
	}

	/** 삭제를 막지 않는 신청(REQUESTED) 한 건을 만들어 거래 이력을 남긴다. */
	private void persistRental(Long clothingId) {
		LocalDate day = LocalDate.of(2027, 1, 20);
		transaction.executeWithoutResult(status -> em.persist(Rental.request(em.find(Clothing.class, clothingId),
				em.find(User.class, borrowerId), new RentalPeriod(day, day.plusDays(1)), TradeMethod.DIRECT,
				LocalDateTime.of(2026, 12, 6, 10, 0))));
	}

	private long count(String table, String key) {
		return jdbc.queryForObject("select count(*) from " + table + " where image_key = ?", Long.class, key);
	}
}
