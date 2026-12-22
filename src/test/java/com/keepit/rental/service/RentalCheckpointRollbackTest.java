package com.keepit.rental.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.image.entity.Image;
import com.keepit.region.entity.Region;
import com.keepit.rental.dto.CheckpointPhotoUploadRequest;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.user.entity.User;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 체크포인트 사진 교체 트랜잭션의 롤백 경계를 실제 MySQL로 확인한다.
 * 교체는 "이 단계 사진을 먼저 지우고(JPQL 벌크 delete) 새 이미지를 연결"하는 순서라,
 * 연결이 실패했을 때 지우기까지 함께 되돌아가지 않으면 올려 둔 사진이 사라진다.
 *
 * <p>@DataJpaTest는 테스트 전체가 한 트랜잭션이라 서비스 자체의 롤백을 볼 수 없어서 @SpringBootTest를 쓰고
 * 테스트에는 트랜잭션을 걸지 않는다. 같은 설정의 다른 테스트와 DB를 공유하므로 시드 데이터에 기대지 않고
 * 직접 만든 행만 쓰며, 끝나면 이 테스트가 만든 행만 id로 지운다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class RentalCheckpointRollbackTest {

	private static final String NOT_EXISTING_IMAGE_SQL = "select coalesce(max(id), 0) + 1000 from images";

	@Autowired
	private RentalCheckpointService checkpointService;
	@Autowired
	private TransactionTemplate transactionTemplate;
	@Autowired
	private EntityManager em;
	@Autowired
	private JdbcTemplate jdbcTemplate;

	private Long ownerId;
	private Long borrowerId;
	private Long rentalId;
	private Long clothingId;
	private Integer regionId;
	private final List<Long> imageIds = new ArrayList<>();

	@BeforeEach
	void setUp() {
		transactionTemplate.executeWithoutResult(status -> {
			// 거래 한 건을 전달 직전(ACCEPTED)까지 만들어 둔다. HANDOVER 사진은 이 상태에서 주인이 올린다.
			User owner = User.builder().kakaoId("k-photo-rollback-owner").nickname("사진롤백주인").build();
			User borrower = User.builder().kakaoId("k-photo-rollback-borrower").nickname("사진롤백대여자").build();
			em.persist(owner);
			em.persist(borrower);
			Region region = Region.builder().sido("테스트").sigungu("사진롤백구").open(true).build();
			em.persist(region);
			Clothing clothing = Clothing.builder()
					.owner(owner).region(region).title("롤백 확인 원피스")
					.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
					.rentalFee(10000).deliveryAvailable(false)
					.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
					.build();
			em.persist(clothing);

			LocalDateTime now = LocalDateTime.of(2026, 12, 20, 10, 0);
			RentalPeriod period = new RentalPeriod(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23));
			Rental rental = Rental.request(clothing, borrower, period, TradeMethod.DIRECT, now);
			rental.accept(now);
			em.persist(rental);

			// 처음 올릴 사진 3장과, 교체에 쓸 사진 3장을 주인이 올려 둔 상태로 만든다.
			for (String name : List.of("first-front", "first-back", "first-label",
					"next-front", "next-back", "next-label")) {
				Image image = Image.builder()
						.uploader(owner)
						.imageKey("rentals/rollback-" + name + ".jpg")
						.serverReceivedAt(LocalDateTime.of(2026, 12, 20, 9, 55))
						.build();
				em.persist(image);
				imageIds.add(image.getId());
			}

			ownerId = owner.getId();
			borrowerId = borrower.getId();
			clothingId = clothing.getId();
			rentalId = rental.getId();
			regionId = region.getId();
		});
	}

	/** 이 테스트가 만든 행만 id로 지운다(외래 키 순서: 사진 → 거래 → 옷 → 이미지 → 지역·사용자). */
	@AfterEach
	void cleanUp() {
		if (rentalId != null) {
			jdbcTemplate.update("delete from rental_photos where rental_id = ?", rentalId);
			jdbcTemplate.update("delete from rental_status_logs where rental_id = ?", rentalId);
			jdbcTemplate.update("delete from rentals where id = ?", rentalId);
		}
		if (clothingId != null) {
			jdbcTemplate.update("delete from clothes where id = ?", clothingId);
		}
		for (Long imageId : imageIds) {
			jdbcTemplate.update("delete from images where id = ?", imageId);
		}
		if (regionId != null) {
			jdbcTemplate.update("delete from regions where id = ?", regionId);
		}
		for (Long userId : List.of(ownerId, borrowerId)) {
			if (userId != null) {
				jdbcTemplate.update("delete from users where id = ?", userId);
			}
		}
	}

	@Test
	void 교체가_실패하면_먼저_올린_사진이_그대로_남는다() {
		// 전면·후면·라벨 세 장을 먼저 올린다.
		checkpointService.uploadPhotos(ownerId, rentalId, RentalPhotoStage.HANDOVER,
				List.of(photo(0, PhotoPart.FRONT), photo(1, PhotoPart.BACK), photo(2, PhotoPart.LABEL)));
		assertThat(savedImageKeys()).containsExactly(
				"rentals/rollback-first-front.jpg",
				"rentals/rollback-first-back.jpg",
				"rentals/rollback-first-label.jpg");

		// 라벨 자리에 없는 이미지를 넣어 연결(link) 단계에서 실패시킨다.
		Long missingImageId = jdbcTemplate.queryForObject(NOT_EXISTING_IMAGE_SQL, Long.class);
		List<CheckpointPhotoUploadRequest.Photo> replacement = List.of(
				photo(3, PhotoPart.FRONT), photo(4, PhotoPart.BACK),
				new CheckpointPhotoUploadRequest.Photo(missingImageId, PhotoPart.LABEL));

		assertThatThrownBy(() -> checkpointService.uploadPhotos(
				ownerId, rentalId, RentalPhotoStage.HANDOVER, replacement))
				.extracting("responseCode").isEqualTo(RentalErrorCode.CHECKPOINT_IMAGE_UNUSABLE);

		// 교체가 실패했으면 먼저 지운 사진까지 되돌아가 처음 세 장이 그대로 있어야 한다.
		assertThat(savedImageKeys()).containsExactly(
				"rentals/rollback-first-front.jpg",
				"rentals/rollback-first-back.jpg",
				"rentals/rollback-first-label.jpg");

		// 교체에 쓰려던 이미지도 연결되지 않은 상태로 남아야 다시 올릴 수 있다.
		assertThat(linkedAtOf(imageIds.get(3))).isNull();
		assertThat(linkedAtOf(imageIds.get(4))).isNull();
	}

	@Test
	void 전부_새_이미지로_올리면_교체된다() {
		checkpointService.uploadPhotos(ownerId, rentalId, RentalPhotoStage.HANDOVER,
				List.of(photo(0, PhotoPart.FRONT), photo(1, PhotoPart.BACK), photo(2, PhotoPart.LABEL)));

		checkpointService.uploadPhotos(ownerId, rentalId, RentalPhotoStage.HANDOVER,
				List.of(photo(3, PhotoPart.FRONT), photo(4, PhotoPart.BACK), photo(5, PhotoPart.LABEL)));

		// 먼저 올린 사진은 지워지고 새 사진만 남는다.
		assertThat(savedImageKeys()).containsExactly(
				"rentals/rollback-next-front.jpg",
				"rentals/rollback-next-back.jpg",
				"rentals/rollback-next-label.jpg");
	}

	/**
	 * 한 장만 바꾸려고 나머지를 그대로 보내면 접수되지 않는다.
	 * 이미지 연결(link)이 "아직 연결되지 않은 이미지"만 받기 때문으로, 교체는 세 장을 모두 새로 올려야 한다.
	 */
	@Test
	void 이미_연결된_이미지를_다시_보내면_교체되지_않는다() {
		checkpointService.uploadPhotos(ownerId, rentalId, RentalPhotoStage.HANDOVER,
				List.of(photo(0, PhotoPart.FRONT), photo(1, PhotoPart.BACK), photo(2, PhotoPart.LABEL)));

		// 전면만 새 이미지로 바꾸고 후면·라벨은 먼저 올린 이미지를 그대로 보낸다.
		List<CheckpointPhotoUploadRequest.Photo> partial = List.of(
				photo(3, PhotoPart.FRONT), photo(1, PhotoPart.BACK), photo(2, PhotoPart.LABEL));

		assertThatThrownBy(() -> checkpointService.uploadPhotos(
				ownerId, rentalId, RentalPhotoStage.HANDOVER, partial))
				.extracting("responseCode").isEqualTo(RentalErrorCode.CHECKPOINT_IMAGE_UNUSABLE);

		// 실패했으므로 먼저 올린 세 장이 그대로 남는다.
		assertThat(savedImageKeys()).containsExactly(
				"rentals/rollback-first-front.jpg",
				"rentals/rollback-first-back.jpg",
				"rentals/rollback-first-label.jpg");
	}

	private CheckpointPhotoUploadRequest.Photo photo(int imageIndex, PhotoPart part) {
		return new CheckpointPhotoUploadRequest.Photo(imageIds.get(imageIndex), part);
	}

	private List<String> savedImageKeys() {
		return jdbcTemplate.queryForList(
				"select image_key from rental_photos where rental_id = ? and stage = 'HANDOVER' order by sort_order",
				String.class, rentalId);
	}

	private LocalDateTime linkedAtOf(Long imageId) {
		return jdbcTemplate.queryForObject("select linked_at from images where id = ?", LocalDateTime.class, imageId);
	}

}
