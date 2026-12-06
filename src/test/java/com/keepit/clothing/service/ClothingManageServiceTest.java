package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingCardResponse;
import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.region.entity.Region;
import com.keepit.user.entity.User;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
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
 * 옷 대여 중지·재개(#49)를 실제 MySQL(Testcontainers)에서 확인한다.
 * 본인 확인·삭제 확인·옷 행 잠금(OwnedClothingLoader)과, 중지 후 목록·상세에 보이는 모습까지 본다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClothingManageService.class, OwnedClothingLoader.class,
		ClothingQueryService.class, LocalFileUploader.class})
@ActiveProfiles("test")
class ClothingManageServiceTest {

	private static final int MAPO = 14;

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

		assertThat(queryService.getList(null, null, 50).content()).extracting(ClothingCardResponse::clothesId)
				.doesNotContain(clothing.getId());
		assertThat(queryService.getDetail(clothing.getId()).status()).isEqualTo(ClothingStatus.PAUSED);

		manageService.changeRentalStatus(owner.getId(), clothing.getId(), ClothingStatus.AVAILABLE);
		flushAndClear();

		assertThat(queryService.getList(null, null, 50).content()).extracting(ClothingCardResponse::clothesId)
				.contains(clothing.getId());
	}

	@Test
	@DisplayName("옷 행을 PESSIMISTIC_WRITE(SELECT ... FOR UPDATE)로 잠근 채 돌려준다")
	void 옷_행_잠금() {
		Clothing locked = ownedClothingLoader.lockOwned(owner.getId(), clothing.getId());

		assertThat(em.getEntityManager().getLockMode(locked)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
	}

}
