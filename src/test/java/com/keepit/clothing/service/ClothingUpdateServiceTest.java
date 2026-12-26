package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingDetailResponse;
import com.keepit.clothing.dto.ClothingIdResponse;
import com.keepit.clothing.dto.ClothingPhotoDescriptionRequest;
import com.keepit.clothing.dto.ClothingUpdateRequest;
import com.keepit.clothing.dto.MeasurementRequest;
import com.keepit.clothing.dto.UnavailablePeriodRequest;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.image.config.FileDeletionExecutorConfig;
import com.keepit.image.service.FileDeletionService;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 옷 수정(#51)을 실제 MySQL(Testcontainers)에서 확인한다.
 * 필드 전체 교체, 컬러·대여 불가 기간 교체, 사진 설명(보낸 것만), 하자 여부 고정, 지역·지난 기간 규칙(12/06 결정)을 본다.
 * 지금 시각은 고정 Clock(2026-12-10 12:00 KST)이라, 테스트의 TODAY와 서비스의 오늘이 자정을 넘겨도 어긋나지 않는다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClothingManageService.class,
		OwnedClothingLoader.class, ClothingQueryService.class, LocalFileUploader.class, FileDeletionService.class,
		FileDeletionExecutorConfig.class,
		ClothingUpdateServiceTest.FixedClockConfig.class})
@ActiveProfiles("test")
class ClothingUpdateServiceTest {

	private static final int MAPO = 14;
	private static final int OTHER_REGION = 15;
	private static final BigDecimal LEN = new BigDecimal("60.0");
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);
	private static final LocalDate TODAY = NOW.toLocalDate();

	/** 서비스에 넣는 고정 Clock. TODAY와 같은 시각에서 나온다. */
	@TestConfiguration
	static class FixedClockConfig {

		@Bean
		Clock clock() {
			return Clock.fixed(NOW.atZone(ClockConfig.SEOUL).toInstant(), ClockConfig.SEOUL);
		}

	}

	@Autowired
	private TestEntityManager em;
	@Autowired
	private ClothingManageService manageService;
	@Autowired
	private ClothingQueryService queryService;

	private User owner;
	private User other;
	private Clothing clothing;
	private List<ClothingPhoto> photos;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-update-owner").nickname("수정주인").build());
		other = em.persist(User.builder().kakaoId("k-update-other").nickname("수정다른회원").build());
		clothing = persistClothing(false, null);
		flushAndClear();
	}

	/** 상의(총장·어깨), 컬러 NAVY, 지난 기간 1개·앞으로의 기간 1개, 사진 3장(설명 있음)인 옷. */
	private Clothing persistClothing(boolean hasDefect, String defectDescription) {
		Clothing saved = em.persist(Clothing.builder()
				.owner(owner).region(em.find(Region.class, MAPO)).title("수정 전 셔츠").description("수정 전 설명")
				.category(ClothingCategory.TOP).size(ClothingSize.M)
				.totalLength(LEN).shoulderWidth(new BigDecimal("45.0"))
				.hasDefect(hasDefect).defectDescription(defectDescription)
				.rentalFee(10000).deliveryAvailable(true).deliveryFee(3000)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		em.persist(new ClothingColor(saved, Color.NAVY));
		em.persist(ClothingUnavailablePeriod.builder().clothing(saved)
				.startDate(TODAY.minusDays(10)).endDate(TODAY.minusDays(8)).build());
		em.persist(ClothingUnavailablePeriod.builder().clothing(saved)
				.startDate(TODAY.plusDays(10)).endDate(TODAY.plusDays(12)).build());
		photos = new ArrayList<>();
		PhotoPart[] parts = {PhotoPart.FRONT, PhotoPart.BACK, PhotoPart.LABEL};
		for (int i = 0; i < parts.length; i++) {
			photos.add(em.persist(ClothingPhoto.builder().clothing(saved).photoPart(parts[i])
					.imageKey("clothes/update/" + i + ".jpg").sortOrder(i).description("설명" + i)
					.serverReceivedAt(LocalDateTime.of(2026, 12, 6, 9, 0)).build()));
		}
		return saved;
	}

	private void flushAndClear() {
		em.flush();
		em.clear();
	}

	/** 테스트마다 필요한 값만 바꿔 쓰는 수정 요청. 기본값은 저장된 옷과 다른 값으로 바꾸는 통과 요청. */
	private static final class Req {
		String title = "수정 후 셔츠";
		String description = "수정 후 설명";
		ClothingCategory category = ClothingCategory.TOP;
		ClothingSize size = ClothingSize.L;
		List<Color> colors = List.of(Color.BLACK);
		MeasurementRequest measurement = new MeasurementRequest(new BigDecimal("70.0"), null, null, null, null,
				null, null, null);
		String defectDescription = null;
		Integer regionId = MAPO;
		Integer rentalFee = 20000;
		Boolean deliveryAvailable = false;
		Integer deliveryFee = 5000;
		LaundryBy laundryBy = LaundryBy.BORROWER;
		LaundryMethod laundryMethod = null;
		List<UnavailablePeriodRequest> periods = List.of(new UnavailablePeriodRequest(TODAY.plusDays(20),
				TODAY.plusDays(21)));
		List<ClothingPhotoDescriptionRequest> photos = null;

		ClothingUpdateRequest build() {
			return new ClothingUpdateRequest(title, description, category, size, colors, measurement,
					defectDescription, regionId, rentalFee, deliveryAvailable, deliveryFee, laundryBy, laundryMethod,
					periods, photos);
		}
	}

	private ClothingDetailResponse update(Req req) {
		ClothingIdResponse response = manageService.update(owner.getId(), clothing.getId(), req.build());
		assertThat(response.clothesId()).isEqualTo(clothing.getId());
		flushAndClear();
		return queryService.getDetail(clothing.getId());
	}

	private void assertError(Long userId, Req req, ClothingErrorCode expected) {
		assertThatThrownBy(() -> manageService.update(userId, clothing.getId(), req.build()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(expected);
	}

	private String titleInDb() {
		flushAndClear();
		return em.find(Clothing.class, clothing.getId()).getTitle();
	}

	@Test
	@DisplayName("본인 옷의 필드를 전체 교체한다(택배 불가면 택배비 null, 세탁 방법 생략은 DRY_CLEAN)")
	void 전체_교체() {
		ClothingDetailResponse detail = update(new Req());

		assertThat(detail.title()).isEqualTo("수정 후 셔츠");
		assertThat(detail.description()).isEqualTo("수정 후 설명");
		assertThat(detail.size()).isEqualTo(ClothingSize.L);
		assertThat(detail.measurement().totalLength()).isEqualByComparingTo("70.0");
		assertThat(detail.measurement().shoulderWidth()).isNull();
		assertThat(detail.colors()).containsExactly(Color.BLACK);
		assertThat(detail.rentalFee()).isEqualTo(20000);
		assertThat(detail.deliveryAvailable()).isFalse();
		assertThat(detail.deliveryFee()).isNull();
		assertThat(detail.laundryBy()).isEqualTo(LaundryBy.BORROWER);
		assertThat(detail.laundryMethod()).isEqualTo(LaundryMethod.DRY_CLEAN);
		assertThat(detail.unavailablePeriods()).extracting(ClothingDetailResponse.UnavailablePeriod::startDate)
				.containsExactly(TODAY.plusDays(20));
		assertThat(detail.status()).isEqualTo(ClothingStatus.AVAILABLE);
		assertThat(detail.hasDefect()).isFalse();
	}

	@Test
	@DisplayName("남의 옷은 CLOTHING_403_1이고 바뀌지 않는다")
	void 남의_옷() {
		assertError(other.getId(), new Req(), ClothingErrorCode.NOT_CLOTHING_OWNER);
		assertThat(titleInDb()).isEqualTo("수정 전 셔츠");
	}

	@Test
	@DisplayName("삭제된 옷·없는 옷은 CLOTHING_404_1")
	void 삭제된_옷과_없는_옷() {
		manageService.delete(owner.getId(), clothing.getId());
		flushAndClear();
		assertError(owner.getId(), new Req(), ClothingErrorCode.CLOTHING_NOT_FOUND);

		assertThatThrownBy(() -> manageService.update(owner.getId(), clothing.getId() + 1000, new Req().build()))
				.isInstanceOf(ClothingException.class)
				.extracting("responseCode").isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND);
	}

	@Test
	@DisplayName("카테고리를 하의로 바꾸면 하의에 없는 실측은 null로 저장된다")
	void 카테고리_변경_실측_정리() {
		Req req = new Req();
		req.category = ClothingCategory.BOTTOM;
		req.measurement = new MeasurementRequest(new BigDecimal("100.0"), new BigDecimal("45.0"), null, null,
				new BigDecimal("38.0"), null, null, null);

		ClothingDetailResponse detail = update(req);

		assertThat(detail.measurement().totalLength()).isEqualByComparingTo("100.0");
		assertThat(detail.measurement().waistWidth()).isEqualByComparingTo("38.0");
		assertThat(detail.measurement().shoulderWidth()).isNull();
	}

	@Test
	@DisplayName("잡화로 바꾸면 사이즈 FREE, 실측은 모두 null")
	void 잡화로_변경() {
		Req req = new Req();
		req.category = ClothingCategory.ACC;
		req.size = null;

		ClothingDetailResponse detail = update(req);

		assertThat(detail.size()).isEqualTo(ClothingSize.FREE);
		assertThat(detail.measurement().totalLength()).isNull();
	}

	@Test
	@DisplayName("필드 규칙은 등록과 같다(필수 실측·사이즈·컬러 중복·택배비)")
	void 필드_규칙() {
		Req measurement = new Req();
		measurement.category = ClothingCategory.BOTTOM;
		assertError(owner.getId(), measurement, ClothingErrorCode.REQUIRED_MEASUREMENT_MISSING);

		Req size = new Req();
		size.size = null;
		assertError(owner.getId(), size, ClothingErrorCode.SIZE_REQUIRED);

		Req color = new Req();
		color.colors = List.of(Color.BLACK, Color.BLACK);
		assertError(owner.getId(), color, ClothingErrorCode.DUPLICATE_COLOR);

		Req delivery = new Req();
		delivery.deliveryAvailable = true;
		delivery.deliveryFee = null;
		assertError(owner.getId(), delivery, ClothingErrorCode.DELIVERY_FEE_REQUIRED);

		assertThat(titleInDb()).isEqualTo("수정 전 셔츠");
	}

	@Test
	@DisplayName("컬러: 하나를 남기고 하나를 추가해도(PK 중복 없이) 반영된다")
	void 컬러_유지_추가() {
		Req req = new Req();
		req.colors = List.of(Color.NAVY, Color.WHITE);

		assertThat(update(req).colors()).containsExactlyInAnyOrder(Color.NAVY, Color.WHITE);

		Req same = new Req();
		same.colors = List.of(Color.WHITE, Color.NAVY);
		assertThat(update(same).colors()).containsExactlyInAnyOrder(Color.NAVY, Color.WHITE);
	}

	@Test
	@DisplayName("대여 불가 기간: 지난 기간은 빼고 저장하고(400 아님), 빈 목록이면 모두 지운다")
	void 대여_불가_기간() {
		Req req = new Req();
		req.periods = List.of(
				new UnavailablePeriodRequest(TODAY.minusDays(10), TODAY.minusDays(8)),
				new UnavailablePeriodRequest(TODAY.minusDays(1), TODAY),
				new UnavailablePeriodRequest(TODAY.plusDays(10), TODAY.plusDays(12)));

		assertThat(update(req).unavailablePeriods()).extracting(ClothingDetailResponse.UnavailablePeriod::startDate)
				.containsExactly(TODAY.minusDays(1), TODAY.plusDays(10));

		Req none = new Req();
		none.periods = null;
		assertThat(update(none).unavailablePeriods()).isEmpty();
	}

	@Test
	@DisplayName("남은 대여 불가 기간의 시작일이 종료일보다 뒤면 CLOTHING_400_9")
	void 잘못된_기간() {
		Req req = new Req();
		req.periods = List.of(new UnavailablePeriodRequest(TODAY.plusDays(5), TODAY.plusDays(3)));
		assertError(owner.getId(), req, ClothingErrorCode.INVALID_UNAVAILABLE_PERIOD);
	}

	@Test
	@DisplayName("하자 없음인 옷에 하자 설명을 보내도 null로 둔다")
	void 하자_없음_설명_무시() {
		Req req = new Req();
		req.defectDescription = "얼룩 있음";

		ClothingDetailResponse detail = update(req);

		assertThat(detail.hasDefect()).isFalse();
		assertThat(detail.defectDescription()).isNull();
	}

	@Test
	@DisplayName("하자 있음인 옷은 하자 설명을 바꿀 수 있고, 비우면 CLOTHING_400_7")
	void 하자_있음_설명() {
		clothing = persistClothing(true, "소매 얼룩");
		flushAndClear();

		Req req = new Req();
		req.defectDescription = "소매 얼룩, 단추 하나 교체";
		ClothingDetailResponse detail = update(req);
		assertThat(detail.hasDefect()).isTrue();
		assertThat(detail.defectDescription()).isEqualTo("소매 얼룩, 단추 하나 교체");

		Req blank = new Req();
		blank.defectDescription = " ";
		assertError(owner.getId(), blank, ClothingErrorCode.DEFECT_DESCRIPTION_REQUIRED);
	}

	@Test
	@DisplayName("사진 설명: 보낸 사진만 바꾸고, 빈 값은 삭제(null), 보내지 않은 사진은 그대로다")
	void 사진_설명() {
		Req req = new Req();
		req.photos = List.of(
				new ClothingPhotoDescriptionRequest(photos.get(0).getId(), "앞면 보풀"),
				new ClothingPhotoDescriptionRequest(photos.get(1).getId(), "  "));

		ClothingDetailResponse detail = update(req);

		assertThat(detail.photos()).extracting(ClothingDetailResponse.Photo::description)
				.containsExactly("앞면 보풀", null, "설명2");
		assertThat(detail.photos()).extracting(ClothingDetailResponse.Photo::photoId)
				.containsExactly(photos.get(0).getId(), photos.get(1).getId(), photos.get(2).getId());
	}

	@Test
	@DisplayName("사진: 남의 옷 사진·없는 id는 CLOTHING_400_11, 같은 사진 중복은 CLOTHING_400_10이고 아무것도 바뀌지 않는다")
	void 사진_오류() {
		Clothing others = em.persist(Clothing.builder()
				.owner(other).region(em.find(Region.class, MAPO)).title("남의 셔츠")
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(LEN)
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN).build());
		ClothingPhoto othersPhoto = em.persist(ClothingPhoto.builder().clothing(others).photoPart(PhotoPart.FRONT)
				.imageKey("clothes/other/front.jpg").sortOrder(0)
				.serverReceivedAt(LocalDateTime.of(2026, 12, 6, 9, 0)).build());
		flushAndClear();

		Req foreign = new Req();
		foreign.photos = List.of(new ClothingPhotoDescriptionRequest(othersPhoto.getId(), "남의 사진"));
		assertError(owner.getId(), foreign, ClothingErrorCode.UNUSABLE_IMAGE);

		Req missing = new Req();
		missing.photos = List.of(new ClothingPhotoDescriptionRequest(othersPhoto.getId() + 1000, "없는 사진"));
		assertError(owner.getId(), missing, ClothingErrorCode.UNUSABLE_IMAGE);

		Req duplicate = new Req();
		duplicate.photos = List.of(
				new ClothingPhotoDescriptionRequest(photos.get(0).getId(), "하나"),
				new ClothingPhotoDescriptionRequest(photos.get(0).getId(), "둘"));
		assertError(owner.getId(), duplicate, ClothingErrorCode.DUPLICATE_IMAGE);

		assertThat(titleInDb()).isEqualTo("수정 전 셔츠");
	}

	@Test
	@DisplayName("지역: 열린 지역으로는 바꿀 수 있고, 닫힌 지역으로 바꾸면 CLOTHING_400_12")
	void 지역_변경() {
		Req open = new Req();
		open.regionId = OTHER_REGION;
		assertThat(update(open).region().regionId()).isEqualTo(OTHER_REGION);

		Region closed = em.persist(Region.builder().sido("테스트").sigungu("닫힌구").open(false).build());
		flushAndClear();
		Req toClosed = new Req();
		toClosed.regionId = closed.getId();
		assertError(owner.getId(), toClosed, ClothingErrorCode.REGION_NOT_SELECTABLE);
	}

	@Test
	@DisplayName("지역: 등록 뒤 닫힌 지역이어도 그대로 두는 수정은 된다")
	void 닫힌_지역_유지() {
		Region closed = em.persist(Region.builder().sido("테스트").sigungu("닫힌구").open(false).build());
		em.getEntityManager().createNativeQuery("update clothes set region_id = ? where id = ?")
				.setParameter(1, closed.getId())
				.setParameter(2, clothing.getId())
				.executeUpdate();
		flushAndClear();

		Req req = new Req();
		req.regionId = closed.getId();

		assertThat(update(req).region().regionId()).isEqualTo(closed.getId());
	}

	@Test
	@DisplayName("진행 중 거래가 있어도 수정되고, 그 거래의 신청 당시 대여료·택배비는 그대로다")
	void 진행_중_거래() {
		User borrower = em.persist(User.builder().kakaoId("k-update-borrower").nickname("수정대여자").build());
		Rental rental = em.persist(Rental.request(em.find(Clothing.class, clothing.getId()), borrower,
				new RentalPeriod(TODAY.plusDays(30), TODAY.plusDays(31)), TradeMethod.DELIVERY,
				LocalDateTime.of(2026, 12, 6, 10, 0)));
		em.flush();
		em.getEntityManager().createNativeQuery("update rentals set status = 'ACCEPTED' where id = ?")
				.setParameter(1, rental.getId())
				.executeUpdate();
		flushAndClear();

		update(new Req());

		Rental reloaded = em.find(Rental.class, rental.getId());
		assertThat(reloaded.getAppliedRentalFee()).isEqualTo(10000);
		assertThat(reloaded.getAppliedDeliveryFee()).isEqualTo(3000);
	}

	@Test
	@DisplayName("대여 중지(PAUSED) 옷도 수정되고 상태는 그대로다")
	void 중지된_옷_수정() {
		manageService.changeRentalStatus(owner.getId(), clothing.getId(), ClothingStatus.PAUSED);
		flushAndClear();

		assertThat(update(new Req()).status()).isEqualTo(ClothingStatus.PAUSED);
	}

	@Test
	@DisplayName("수정은 옷 행을 PESSIMISTIC_WRITE로 잠근 채 처리한다")
	void 수정_잠금() {
		manageService.update(owner.getId(), clothing.getId(), new Req().build());

		Clothing updated = em.find(Clothing.class, clothing.getId());
		assertThat(em.getEntityManager().getLockMode(updated)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
	}

}
