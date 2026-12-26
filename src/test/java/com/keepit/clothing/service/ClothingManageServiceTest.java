package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingCardResponse;
import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.image.config.FileDeletionExecutorConfig;
import com.keepit.image.entity.Image;
import com.keepit.image.service.FileDeletionService;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 옷 대여 중지·재개(#49)와 삭제(#52)를 실제 MySQL(Testcontainers)에서 확인한다.
 * 본인 확인·삭제 확인·옷 행 잠금(OwnedClothingLoader)과, 바뀐 뒤 목록·상세에 보이는 모습까지 본다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClockConfig.class, ClothingManageService.class,
		OwnedClothingLoader.class, ClothingQueryService.class, LocalFileUploader.class, FileDeletionService.class,
		FileDeletionExecutorConfig.class})
@ActiveProfiles("test")
class ClothingManageServiceTest {

	private static final int MAPO = 14;

	/** 삭제를 막아야 하는 거래 상태(테스트의 기대값). 대여 상태가 새로 생기면 아래 분류 테스트가 실패해 알려 준다. */
	private static final Set<RentalStatus> EXPECTED_BLOCKING = EnumSet.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);
	/** 있어도 삭제할 수 있는 거래 상태(대기·끝난 거래). */
	private static final Set<RentalStatus> EXPECTED_ALLOWING = EnumSet.of(
			RentalStatus.REQUESTED, RentalStatus.COMPLETED, RentalStatus.REJECTED, RentalStatus.EXPIRED,
			RentalStatus.INVALIDATED, RentalStatus.CANCELED);

	@Autowired
	private TestEntityManager em;
	@Autowired
	private ClothingManageService manageService;
	@Autowired
	private OwnedClothingLoader ownedClothingLoader;
	@Autowired
	private ClothingQueryService queryService;

	private User owner;
	private User other;
	private Clothing clothing;
	private int borrowerSeq;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-manage-owner").nickname("옷장주인").build());
		other = em.persist(User.builder().kakaoId("k-manage-other").nickname("다른회원").build());
		clothing = em.persist(Clothing.builder()
				.owner(owner).region(em.find(Region.class, MAPO)).title("대여 중지 확인 셔츠")
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		flushAndClear();
	}

	private void flushAndClear() {
		em.flush();
		em.clear();
	}

	private ClothingStatus statusInDb() {
		flushAndClear();
		return em.find(Clothing.class, clothing.getId()).getStatus();
	}

	private void markDeleted() {
		em.getEntityManager().createNativeQuery("update clothes set deleted_at = ? where id = ?")
				.setParameter(1, LocalDateTime.of(2026, 12, 6, 15, 0))
				.setParameter(2, clothing.getId())
				.executeUpdate();
		flushAndClear();
	}

	/**
	 * 이 옷에 대여 건을 하나 만들고 상태를 바꿔 둔다. 대여 파트 코드는 그대로 쓰고(Rental.request),
	 * 상태 전이 과정은 이 테스트의 관심이 아니라서 상태만 SQL로 바꾼다.
	 */
	private void persistRental(RentalStatus status) {
		borrowerSeq++;
		User borrower = em.persist(User.builder().kakaoId("k-manage-borrower-" + borrowerSeq)
				.nickname("대여자" + borrowerSeq).build());
		LocalDate day = LocalDate.of(2026, 12, 20).plusDays(borrowerSeq * 10L);
		Rental rental = em.persist(Rental.request(em.find(Clothing.class, clothing.getId()), borrower,
				new RentalPeriod(day, day.plusDays(1)), TradeMethod.DIRECT, LocalDateTime.of(2026, 12, 6, 10, 0)));
		em.flush();
		em.getEntityManager().createNativeQuery("update rentals set status = ? where id = ?")
				.setParameter(1, status.name())
				.setParameter(2, rental.getId())
				.executeUpdate();
		flushAndClear();
	}

	private LocalDateTime deletedAtInDb() {
		flushAndClear();
		return em.find(Clothing.class, clothing.getId()).getDeletedAt();
	}

	@Test
	@DisplayName("본인 옷은 대여 중지 → 재개로 바뀌고, 응답과 DB에 현재 상태가 남는다")
	void 본인_옷_중지_재개() {
		ClothingRentalStatusResponse paused = manageService.changeRentalStatus(owner.getId(), clothing.getId(),
				ClothingStatus.PAUSED);

		assertThat(paused).isEqualTo(new ClothingRentalStatusResponse(clothing.getId(), ClothingStatus.PAUSED));
		assertThat(statusInDb()).isEqualTo(ClothingStatus.PAUSED);

		ClothingRentalStatusResponse resumed = manageService.changeRentalStatus(owner.getId(), clothing.getId(),
				ClothingStatus.AVAILABLE);

		assertThat(resumed.status()).isEqualTo(ClothingStatus.AVAILABLE);
		assertThat(statusInDb()).isEqualTo(ClothingStatus.AVAILABLE);
	}

	@ParameterizedTest
	@EnumSource(ClothingStatus.class)
	@DisplayName("이미 같은 상태로 다시 요청해도 성공하고 상태는 그대로다")
	void 같은_상태_재요청(ClothingStatus status) {
		manageService.changeRentalStatus(owner.getId(), clothing.getId(), status);

		ClothingRentalStatusResponse again = manageService.changeRentalStatus(owner.getId(), clothing.getId(), status);

		assertThat(again.status()).isEqualTo(status);
		assertThat(statusInDb()).isEqualTo(status);
	}

	@Test
	@DisplayName("남의 옷이면 CLOTHING_403_1이고 상태는 바뀌지 않는다")
	void 남의_옷() {
		assertThatThrownBy(() -> manageService.changeRentalStatus(other.getId(), clothing.getId(),
				ClothingStatus.PAUSED))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.NOT_CLOTHING_OWNER);

		assertThat(statusInDb()).isEqualTo(ClothingStatus.AVAILABLE);
	}

	@Test
	@DisplayName("삭제된 옷은 본인 옷이든 남의 옷이든 CLOTHING_404_1")
	void 삭제된_옷() {
		markDeleted();

		for (Long userId : new Long[] {owner.getId(), other.getId()}) {
			assertThatThrownBy(() -> manageService.changeRentalStatus(userId, clothing.getId(), ClothingStatus.PAUSED))
					.isInstanceOf(ClothingException.class)
					.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
		}
	}

	@Test
	@DisplayName("없는 옷 id면 CLOTHING_404_1")
	void 없는_옷() {
		Long notExisting = clothing.getId() + 1000;

		assertThatThrownBy(() -> manageService.changeRentalStatus(owner.getId(), notExisting, ClothingStatus.PAUSED))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
	}

	@Test
	@DisplayName("중지하면 홈 목록에서 빠지고 상세는 PAUSED로 조회되며, 재개하면 목록에 다시 나온다")
	void 중지_후_목록과_상세() {
		manageService.changeRentalStatus(owner.getId(), clothing.getId(), ClothingStatus.PAUSED);
		flushAndClear();

		assertThat(queryService.getList(ClothingSearchCondition.empty(), null, 50).content()).extracting(ClothingCardResponse::clothesId)
				.doesNotContain(clothing.getId());
		assertThat(queryService.getDetail(clothing.getId()).status()).isEqualTo(ClothingStatus.PAUSED);

		manageService.changeRentalStatus(owner.getId(), clothing.getId(), ClothingStatus.AVAILABLE);
		flushAndClear();

		assertThat(queryService.getList(ClothingSearchCondition.empty(), null, 50).content()).extracting(ClothingCardResponse::clothesId)
				.contains(clothing.getId());
	}

	@Test
	@DisplayName("옷 행을 PESSIMISTIC_WRITE(SELECT ... FOR UPDATE)로 잠근 채 돌려준다")
	void 옷_행_잠금() {
		Clothing locked = ownedClothingLoader.lockOwned(owner.getId(), clothing.getId());

		assertThat(em.getEntityManager().getLockMode(locked)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
	}

	@Test
	@DisplayName("거래 이력이 없는 옷을 삭제하면 deleted_at이 기록되고 사진 행·이미지 행이 지워지며 파일 삭제 작업이 등록된다")
	void 이력_없는_옷_삭제() {
		// 이미지 업로드로 만들어진 행과 그 키를 쓰는 등록 사진을 붙여 둔다
		String key = attachPhoto("clothes/manage/front.jpg");

		manageService.delete(owner.getId(), clothing.getId());

		// 옷 행은 soft delete로 남고, 사진 행·이미지 행은 지워진다. 파일은 커밋 뒤에 지우도록 작업만 생긴다
		assertThat(deletedAtInDb()).isNotNull();
		assertThat(countPhotos()).isZero();
		assertThat(countImages(key)).isZero();
		assertThat(countDeletionTasks(key)).isEqualTo(1);
	}

	@ParameterizedTest
	@EnumSource(value = RentalStatus.class, names = {"REQUESTED", "COMPLETED", "REJECTED", "EXPIRED", "INVALIDATED",
			"CANCELED"})
	@DisplayName("신청을 한 번이라도 받은 옷은 상태와 관계없이 삭제해도 사진 행·이미지 행이 남고 파일 삭제 작업도 없다")
	void 이력_있는_옷_삭제(RentalStatus status) {
		// 거래 내역·체크포인트 비교가 읽는 등록 사진과, 삭제를 막지 않는 상태의 신청 한 건
		String key = attachPhoto("clothes/manage/front-" + status + ".jpg");
		persistRental(status);

		manageService.delete(owner.getId(), clothing.getId());

		assertThat(deletedAtInDb()).isNotNull();
		assertThat(countPhotos()).isEqualTo(1);
		assertThat(countImages(key)).isEqualTo(1);
		assertThat(countDeletionTasks(key)).isZero();
	}

	@Test
	@DisplayName("사진을 지울 때 같은 회원의 미연결 업로드와 다른 옷의 사진은 그대로 둔다")
	void 다른_업로드_보존() {
		// 삭제할 옷의 사진, 같은 회원이 등록 중인 미연결 업로드, 같은 회원의 다른 옷 사진
		String target = attachPhoto("clothes/manage/target.jpg");
		String pending = persistImage("clothes/manage/pending.jpg", null);
		Clothing another = em.persist(Clothing.builder()
				.owner(em.find(User.class, owner.getId())).region(em.find(Region.class, MAPO)).title("다른 옷")
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		String anotherKey = persistImage("clothes/manage/another.jpg", LocalDateTime.of(2026, 12, 6, 9, 0));
		em.persist(ClothingPhoto.builder().clothing(another)
				.photoPart(PhotoPart.FRONT).imageKey(anotherKey).sortOrder(0)
				.serverReceivedAt(LocalDateTime.of(2026, 12, 6, 9, 0)).build());
		flushAndClear();

		manageService.delete(owner.getId(), clothing.getId());

		// 삭제한 옷의 사진만 지워지고 나머지 두 이미지는 행도 남고 파일 삭제 작업도 없다
		assertThat(countImages(target)).isZero();
		assertThat(countImages(pending)).isEqualTo(1);
		assertThat(countImages(anotherKey)).isEqualTo(1);
		assertThat(countDeletionTasks(pending)).isZero();
		assertThat(countDeletionTasks(anotherKey)).isZero();
	}

	@Test
	@DisplayName("사진 행만 있고 이미지 행이 없는 옷도 삭제되고, 파일 삭제 작업은 이미지 행이 있던 키만 만든다")
	void 이미지_행_없는_사진() {
		// 이미지 업로드를 거치지 않은 예전 데이터처럼 사진 행만 둔다
		em.persist(ClothingPhoto.builder().clothing(em.find(Clothing.class, clothing.getId()))
				.photoPart(PhotoPart.FRONT).imageKey("clothes/manage/legacy.jpg").sortOrder(0)
				.serverReceivedAt(LocalDateTime.of(2026, 12, 6, 9, 0)).build());
		flushAndClear();

		manageService.delete(owner.getId(), clothing.getId());

		assertThat(deletedAtInDb()).isNotNull();
		assertThat(countPhotos()).isZero();
		assertThat(countDeletionTasks("clothes/manage/legacy.jpg")).isZero();
	}

	@Test
	@DisplayName("남의 옷을 삭제하려 하면 CLOTHING_403_1이고 삭제되지 않는다")
	void 남의_옷_삭제() {
		assertThatThrownBy(() -> manageService.delete(other.getId(), clothing.getId()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.NOT_CLOTHING_OWNER);

		assertThat(deletedAtInDb()).isNull();
	}

	@Test
	@DisplayName("이미 삭제된 옷을 다시 삭제하면 CLOTHING_404_1이고 처음 삭제 시각은 그대로다")
	void 삭제된_옷_재삭제() {
		manageService.delete(owner.getId(), clothing.getId());
		LocalDateTime firstDeletedAt = deletedAtInDb();

		assertThatThrownBy(() -> manageService.delete(owner.getId(), clothing.getId()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
		assertThat(deletedAtInDb()).isEqualTo(firstDeletedAt);
	}

	@Test
	@DisplayName("없는 옷 id를 삭제하면 CLOTHING_404_1")
	void 없는_옷_삭제() {
		assertThatThrownBy(() -> manageService.delete(owner.getId(), clothing.getId() + 1000))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
	}

	@Test
	@DisplayName("대여 중지(PAUSED)된 옷도 삭제할 수 있다")
	void 중지된_옷_삭제() {
		manageService.changeRentalStatus(owner.getId(), clothing.getId(), ClothingStatus.PAUSED);
		flushAndClear();

		manageService.delete(owner.getId(), clothing.getId());

		assertThat(deletedAtInDb()).isNotNull();
	}

	@Test
	@DisplayName("진행 중 거래 상태 상수가 기대값(수락~반납 확인 전)과 같다")
	void 진행_중_상태_상수() {
		assertThat(ClothingRentalStatuses.IN_PROGRESS).isEqualTo(EXPECTED_BLOCKING);
	}

	@ParameterizedTest
	@EnumSource(RentalStatus.class)
	@DisplayName("거래 상태별 삭제: 수락~반납 확인 전이면 CLOTHING_409_1, 대기·끝난 거래만 있으면 삭제된다")
	void 거래_상태별_삭제(RentalStatus status) {
		// 모든 대여 상태가 둘 중 한쪽으로 분류돼 있어야 한다(새 상태가 생기면 여기서 실패)
		assertThat(EXPECTED_BLOCKING.contains(status) != EXPECTED_ALLOWING.contains(status))
				.as("RentalStatus.%s의 삭제 허용 여부를 정해 주세요", status)
				.isTrue();
		persistRental(status);

		if (EXPECTED_BLOCKING.contains(status)) {
			assertThatThrownBy(() -> manageService.delete(owner.getId(), clothing.getId()))
					.isInstanceOf(ClothingException.class)
					.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_IN_PROGRESS_RENTAL);
			assertThat(deletedAtInDb()).isNull();
		} else {
			manageService.delete(owner.getId(), clothing.getId());
			assertThat(deletedAtInDb()).isNotNull();
		}
	}

	@Test
	@DisplayName("완료·거절·취소된 거래가 여러 건 있어도 삭제된다")
	void 끝난_거래만_여러_건() {
		persistRental(RentalStatus.COMPLETED);
		persistRental(RentalStatus.REJECTED);
		persistRental(RentalStatus.CANCELED);

		manageService.delete(owner.getId(), clothing.getId());

		assertThat(deletedAtInDb()).isNotNull();
	}

	@Test
	@DisplayName("끝난 거래 사이에 진행 중 거래가 한 건이라도 있으면 CLOTHING_409_1")
	void 끝난_거래와_진행_중_거래() {
		persistRental(RentalStatus.COMPLETED);
		persistRental(RentalStatus.HANDED_OVER);

		assertThatThrownBy(() -> manageService.delete(owner.getId(), clothing.getId()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_IN_PROGRESS_RENTAL);
		assertThat(deletedAtInDb()).isNull();
	}

	@Test
	@DisplayName("삭제하면 홈 목록에서 빠지고 상세는 CLOTHING_404_1")
	void 삭제_후_목록과_상세() {
		manageService.delete(owner.getId(), clothing.getId());
		flushAndClear();

		assertThat(queryService.getList(ClothingSearchCondition.empty(), null, 50).content()).extracting(ClothingCardResponse::clothesId)
				.doesNotContain(clothing.getId());
		assertThatThrownBy(() -> queryService.getDetail(clothing.getId()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
	}

	@Test
	@DisplayName("삭제는 옷 행을 PESSIMISTIC_WRITE로 잠근 채 처리한다")
	void 삭제_잠금() {
		manageService.delete(owner.getId(), clothing.getId());

		Clothing deleted = em.find(Clothing.class, clothing.getId());
		assertThat(em.getEntityManager().getLockMode(deleted)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
	}

	private long countPhotos() {
		return ((Number) em.getEntityManager()
				.createNativeQuery("select count(*) from clothing_photos where clothing_id = ?")
				.setParameter(1, clothing.getId())
				.getSingleResult()).longValue();
	}

	/** 업로드로 만든 이미지 행(연결 시각 있음)과 그 키를 쓰는 이 옷의 등록 사진을 만들고 키를 돌려준다. */
	private String attachPhoto(String key) {
		LocalDateTime at = LocalDateTime.of(2026, 12, 6, 9, 0);
		persistImage(key, at);
		em.persist(ClothingPhoto.builder().clothing(em.find(Clothing.class, clothing.getId()))
				.photoPart(PhotoPart.FRONT).imageKey(key).sortOrder(0).serverReceivedAt(at).build());
		flushAndClear();
		return key;
	}

	/** 옷 주인이 올린 이미지 행을 만든다. linkedAt이 null이면 아직 등록하지 않은 업로드다. */
	private String persistImage(String key, LocalDateTime linkedAt) {
		Image image = em.persist(Image.builder().uploader(em.find(User.class, owner.getId())).imageKey(key)
				.serverReceivedAt(LocalDateTime.of(2026, 12, 6, 9, 0)).build());
		if (linkedAt != null) {
			em.flush();
			em.getEntityManager().createNativeQuery("update images set linked_at = ? where id = ?")
					.setParameter(1, linkedAt).setParameter(2, image.getId()).executeUpdate();
		}
		return key;
	}

	private long countImages(String key) {
		return ((Number) em.getEntityManager()
				.createNativeQuery("select count(*) from images where image_key = ?")
				.setParameter(1, key)
				.getSingleResult()).longValue();
	}

	private long countDeletionTasks(String key) {
		return ((Number) em.getEntityManager()
				.createNativeQuery("select count(*) from file_deletion_tasks where image_key = ?")
				.setParameter(1, key)
				.getSingleResult()).longValue();
	}

}
