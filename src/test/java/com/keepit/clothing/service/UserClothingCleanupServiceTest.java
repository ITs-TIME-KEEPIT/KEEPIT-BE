package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingCardResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.dto.UserClothingTab;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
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
import com.keepit.holiday.PublicHolidayCalendar;
import com.keepit.image.entity.Image;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.notification.service.NotificationService;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalPhoto;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.rental.service.HolidayDeliveryNoticePolicy;
import com.keepit.rental.service.RentalSchedulePolicy;
import com.keepit.rental.service.RentalService;
import com.keepit.report.entity.DamageClaim;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportType;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 탈퇴 시 옷과 이미지의 보관 기준, 정리 후 기존 조회·대여 서비스의 동작을 MySQL에서 확인한다. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClockConfig.class, LocalFileUploader.class,
		ImageFileStorage.class, UserClothingCleanupService.class, ClothingQueryService.class, ClothingListSupport.class,
		UserClothingQueryService.class, MyClothingQueryService.class, RentalService.class, RentalSupportRepository.class,
		RentalSchedulePolicy.class, HolidayDeliveryNoticePolicy.class, PublicHolidayCalendar.class})
@ActiveProfiles("test")
class UserClothingCleanupServiceTest {

	@Autowired private TestEntityManager em;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private Clock clock;
	@Autowired private UserClothingCleanupService cleanupService;
	@Autowired private ClothingQueryService clothingQueryService;
	@Autowired private UserClothingQueryService userClothingQueryService;
	@Autowired private MyClothingQueryService myClothingQueryService;
	@Autowired private RentalService rentalService;
	@MockitoBean private NotificationService notificationService;

	private LocalDateTime now;
	private User member;
	private User other;

	@BeforeEach
	void setUp() {
		// 탈퇴 회원이 옷 주인인 거래와 대여자인 거래를 모두 준비할 수 있게 한다.
		now = LocalDateTime.now(clock).withNano(0);
		member = em.persist(User.builder().kakaoId("cleanup-member").nickname("탈퇴예정").build());
		other = em.persist(User.builder().kakaoId("cleanup-other").nickname("다른회원").build());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@DisplayName("신청 이력이 없는 옷은 기존 삭제 여부와 관계없이 하위 행과 이미지를 지우고 파일 키만 돌려준다")
	void removesUnreferencedClothing(boolean alreadyDeleted) {
		Clothing clothing = clothing(member, "unused");
		if (alreadyDeleted) {
			clothing.delete(now.minusDays(1));
		}

		// 여러 장의 사진을 모두 반환하고 파일 삭제 작업 등록은 호출자에게 맡긴다.
		assertThat(cleanUp()).containsExactlyInAnyOrder("unused-front.jpg", "unused-back.jpg");
		assertThat(em.find(Clothing.class, clothing.getId())).isNull();
		assertThat(colors(clothing)).isEmpty();
		assertThat(periods(clothing)).isEmpty();
		assertThat(photos(clothing)).isEmpty();
		assertThat(images(member)).isEmpty();
		assertThat(jdbc.queryForList("SELECT image_key FROM file_deletion_tasks WHERE image_key IN (?, ?)",
				String.class, "unused-front.jpg", "unused-back.jpg")).isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RentalStatus.class, names = {
			"REJECTED", "CANCELED", "EXPIRED", "INVALIDATED", "COMPLETED", "REQUESTED"
	})
	@DisplayName("신청이 하나라도 있으면 옷을 숨기고 하위 행과 거래 기록을 보존한다")
	void retainsClothingWithRentalHistory(RentalStatus status) {
		Clothing clothing = clothing(member, "history");
		Rental rental = rental(clothing, other, status);
		em.flush();
		var logs = history(rental);

		// 기한을 넘겨 아직 만료 배치가 처리하지 않은 REQUESTED도 보관 대상이다.
		assertThat(cleanUp()).isEmpty();
		assertThat(em.find(Clothing.class, clothing.getId()).getDeletedAt()).isNotNull();
		assertChildren(clothing);
		assertThat(images(member)).containsExactlyInAnyOrder("history-front.jpg", "history-back.jpg");
		assertThat(em.find(Rental.class, rental.getId()).getStatus()).isEqualTo(status);
		assertThat(history(rental)).isEqualTo(logs);
	}

	@Test
	@DisplayName("이미 삭제한 옷에 신청 이력이 있으면 기존 삭제 시각과 사진을 보존한다")
	void preservesOriginalDeletionTime() {
		// 거절 이력이 있는 옷을 미리 숨겨 탈퇴 시 기존 삭제 시각과 사진이 보존되는지 확인한다.
		Clothing clothing = clothing(member, "hidden");
		rental(clothing, other, RentalStatus.REJECTED);
		clothing.delete(now.minusDays(1));

		assertThat(cleanUp()).isEmpty();
		assertThat(em.find(Clothing.class, clothing.getId()).getDeletedAt()).isEqualTo(now.minusDays(1));
		assertChildren(clothing);
		assertThat(images(member)).containsExactlyInAnyOrder("hidden-front.jpg", "hidden-back.jpg");
	}

	@Test
	@DisplayName("대여자로 올린 사진을 교체하면 이전 키와 방금 올린 미연결 키만 삭제하고 현재 거래 사진은 남긴다")
	void removesRecentUploadAndReplacedCheckpoint() {
		// 탈퇴 회원이 빌린 옷은 다른 회원 소유이므로 등록 사진과 대여 사진을 구분해야 한다.
		Clothing clothing = clothing(other, "borrowed");
		Rental rental = rental(clothing, member, RentalStatus.COMPLETED);
		RentalPhoto previous = checkpoint(rental, member, RentalPhotoStage.RECEIVE, "old.jpg");
		em.remove(previous);
		em.flush();
		RentalPhoto current = checkpoint(rental, member, RentalPhotoStage.RECEIVE, "current.jpg");
		image(member, "recent.jpg", false);

		// linked_at이 남은 이전 이미지와 24시간이 지나지 않은 미연결 이미지를 함께 정리한다.
		assertThat(cleanUp()).containsExactlyInAnyOrder("old.jpg", "recent.jpg");
		assertThat(images(member)).containsExactly("current.jpg");
		assertThat(em.find(RentalPhoto.class, current.getId()).getImageKey()).isEqualTo("current.jpg");
		assertThat(em.find(Clothing.class, clothing.getId()).isDeleted()).isFalse();
		assertChildren(clothing);
	}

	@Test
	@DisplayName("탈퇴 회원이 올린 인계 사진과 파손 신고 영수증은 거래 증빙으로 보존한다")
	void preservesHandoverPhotoAndDamageReceipt() {
		Clothing clothing = clothing(member, "evidence");
		Rental rental = rental(clothing, other, RentalStatus.COMPLETED);
		RentalPhoto handover = checkpoint(rental, member, RentalPhotoStage.HANDOVER, "handover.jpg");

		// 신고가 해결된 후에도 청구에 연결된 영수증과 원본 이미지가 모두 필요하다.
		Report report = em.persist(Report.builder().rental(rental).reporter(member)
				.type(ReportType.DAMAGE_REPAIRABLE).content("수선비 청구").build());
		jdbc.update("UPDATE reports SET status = 'RESOLVED', resolved_at = ? WHERE id = ?", now, report.getId());
		image(member, "receipt.jpg", true);
		DamageClaim claim = em.persist(DamageClaim.builder().report(report)
				.receiptImageKey("receipt.jpg").claimAmount(15000).build());

		assertThat(cleanUp()).isEmpty();
		assertThat(images(member)).containsExactlyInAnyOrder(
				"evidence-front.jpg", "evidence-back.jpg", "handover.jpg", "receipt.jpg");
		assertThat(em.find(RentalPhoto.class, handover.getId()).getImageKey()).isEqualTo("handover.jpg");
		assertThat(em.find(DamageClaim.class, claim.getId()).getReceiptImageKey()).isEqualTo("receipt.jpg");
	}

	@Test
	@DisplayName("같은 회원의 옷도 신청 유무에 따라 나누고 다른 회원의 옷과 미사용 이미지는 건드리지 않는다")
	void separatesClothingByHistoryAndUploader() {
		Clothing unused = clothing(member, "unused");
		Clothing retained = clothing(member, "retained");
		rental(retained, other, RentalStatus.CANCELED);
		Clothing untouched = clothing(other, "other");
		image(other, "other-unlinked.jpg", false);
		image(other, "other-replaced.jpg", true);

		// 회원 전체에 같은 삭제 방식을 적용하거나 다른 업로더의 키까지 수집하지 않는다.
		assertThat(cleanUp()).containsExactlyInAnyOrder("unused-front.jpg", "unused-back.jpg");
		assertThat(em.find(Clothing.class, unused.getId())).isNull();
		assertThat(em.find(Clothing.class, retained.getId()).isDeleted()).isTrue();
		assertThat(em.find(Clothing.class, untouched.getId()).isDeleted()).isFalse();
		assertChildren(untouched);
		assertThat(images(member)).containsExactlyInAnyOrder("retained-front.jpg", "retained-back.jpg");
		assertThat(images(other)).containsExactlyInAnyOrder(
				"other-front.jpg", "other-back.jpg", "other-unlinked.jpg", "other-replaced.jpg");
	}

	@Test
	@DisplayName("정리한 옷은 검색 결과와 개수, 홈·내 옷·회원 프로필 목록에서 모두 빠진다")
	void excludesCleanedClothingFromListsAndSearch() {
		clothing(member, "withdraw-unused");
		Clothing retained = clothing(member, "withdraw-retained");
		rental(retained, other, RentalStatus.COMPLETED);
		Clothing visible = clothing(other, "visible");
		ClothingSearchCondition search = new ClothingSearchCondition(null, null, null, null, null, null, "withdraw");

		// 정리 전에는 두 옷 모두 검색되는 조건으로 정리 후 목록과 개수를 비교한다.
		em.flush();
		assertThat(clothingQueryService.count(search).count()).isEqualTo(2);
		cleanUp();
		assertThat(clothingQueryService.getList(search, null, 20).content()).isEmpty();
		assertThat(clothingQueryService.count(search).count()).isZero();
		assertThat(clothingQueryService.getList(ClothingSearchCondition.empty(), null, 20).content())
				.extracting(ClothingCardResponse::clothesId).containsExactly(visible.getId());

		// 삭제된 옷이 대여 불가 탭으로 이동해 노출되는 경우도 막는다.
		assertThat(myClothingQueryService.getMyList(member.getId(), null, null, 20).content()).isEmpty();
		for (UserClothingTab tab : UserClothingTab.values()) {
			assertThat(userClothingQueryService.getUserList(member.getId(), tab, null, 20).content()).isEmpty();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	@DisplayName("정리한 옷은 상세 조회와 대여가 불가능하고 물리 삭제 여부에 따라 기존 오류를 반환한다")
	void blocksDetailAvailabilityQuoteAndNewRequest(boolean hasHistory) {
		Clothing clothing = clothing(member, "closed");
		if (hasHistory) {
			rental(clothing, other, RentalStatus.REJECTED);
		}
		Long id = clothing.getId();
		var start = now.toLocalDate().plusDays(3);
		RentalPeriod period = new RentalPeriod(start, start.plusDays(2));
		cleanUp();

		// 상세는 두 경우 모두 404이고, 일정은 보관 중인 옷에 한해 대여 불가로 응답한다.
		assertThatExceptionOfType(ClothingException.class).isThrownBy(() -> clothingQueryService.getDetail(id))
				.satisfies(e -> assertThat(e.getResponseCode()).isEqualTo(ClothingErrorCode.CLOTHING_NOT_FOUND));
		if (hasHistory) {
			assertThat(rentalService.getAvailability(id, null, null).rentable()).isFalse();
		} else {
			assertThatExceptionOfType(RentalException.class).isThrownBy(() -> rentalService.getAvailability(id, null, null))
					.satisfies(e -> assertThat(e.getResponseCode()).isEqualTo(RentalErrorCode.CLOTHING_NOT_FOUND));
		}

		// 유효한 날짜와 동의 값을 넘겨 옷 자체가 견적과 신규 신청을 막는지 확인한다.
		RentalErrorCode expected = hasHistory ? RentalErrorCode.CLOTHING_NOT_RENTABLE : RentalErrorCode.CLOTHING_NOT_FOUND;
		assertThatExceptionOfType(RentalException.class)
				.isThrownBy(() -> rentalService.quote(other.getId(), id, period, TradeMethod.DIRECT))
				.satisfies(e -> assertThat(e.getResponseCode()).isEqualTo(expected));
		assertThatExceptionOfType(RentalException.class)
				.isThrownBy(() -> rentalService.request(other.getId(), id, period, TradeMethod.DIRECT, true))
				.satisfies(e -> assertThat(e.getResponseCode()).isEqualTo(expected));
		em.flush();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rentals WHERE clothing_id = ?", Long.class, id))
				.isEqualTo(hasHistory ? 1L : 0L);
	}

	private List<String> cleanUp() {
		// 정리 전후에 영속성 컨텍스트를 비워 실제 DB에 남은 행을 검증한다.
		em.flush();
		em.clear();
		List<String> keys = cleanupService.cleanUp(member.getId());
		em.flush();
		em.clear();
		return keys;
	}

	private Clothing clothing(User owner, String title) {
		// 모든 옷에 색상·불가 기간과 서로 다른 두 장의 등록 사진을 둔다.
		Clothing clothing = em.persist(Clothing.builder().owner(owner).region(em.find(Region.class, 14))
				.title(title).category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN).build());
		em.persist(new ClothingColor(clothing, Color.BLACK));
		em.persist(ClothingUnavailablePeriod.builder().clothing(clothing)
				.startDate(now.toLocalDate().plusDays(10)).endDate(now.toLocalDate().plusDays(11)).build());
		photo(clothing, PhotoPart.FRONT, title + "-front.jpg", 0);
		photo(clothing, PhotoPart.BACK, title + "-back.jpg", 1);
		return clothing;
	}

	private void photo(Clothing clothing, PhotoPart part, String key, int order) {
		image(clothing.getOwner(), key, true);
		em.persist(ClothingPhoto.builder().clothing(clothing).photoPart(part).imageKey(key)
				.sortOrder(order).serverReceivedAt(now).build());
	}

	private void image(User uploader, String key, boolean linked) {
		// 사진 테이블의 참조와 이미지 연결 시각은 독립적이다. 교체 후에도 연결 시각은 남는다.
		Image image = em.persist(Image.builder().uploader(uploader).imageKey(key).serverReceivedAt(now).build());
		if (linked) {
			jdbc.update("UPDATE images SET linked_at = ? WHERE id = ?", now, image.getId());
		}
	}

	private RentalPhoto checkpoint(Rental rental, User uploader, RentalPhotoStage stage, String key) {
		image(uploader, key, true);
		return em.persist(RentalPhoto.builder().rental(rental).uploader(uploader).stage(stage)
				.photoPart(PhotoPart.FRONT).imageKey(key).sortOrder(0).serverReceivedAt(now).build());
	}

	private Rental rental(Clothing clothing, User borrower, RentalStatus status) {
		// 신청이 끝난 경우와 기한만 지난 경우를 실제 상태 전이 및 이력으로 구분한다.
		var start = now.toLocalDate().minusDays(4);
		Rental rental = em.persist(Rental.request(clothing, borrower, new RentalPeriod(start, start.plusDays(2)),
				TradeMethod.DIRECT, now.minusDays(7)));
		em.persist(rental.createdLog());
		switch (status) {
			case REQUESTED -> { }
			case REJECTED -> em.persist(rental.reject(RejectReason.OWNER_USE, null));
			case CANCELED -> em.persist(rental.cancel(ActorType.BORROWER, null));
			case EXPIRED -> em.persist(rental.expire());
			case INVALIDATED -> em.persist(rental.invalidate());
			case COMPLETED -> {
				em.persist(rental.accept(now.minusDays(6)));
				em.persist(rental.handOver(now.minusDays(4)));
				em.persist(rental.receive(now.minusDays(4).plusHours(1)));
				em.persist(rental.returnItem(now.minusDays(2)));
				em.persist(rental.complete(now.minusDays(1)));
			}
			default -> throw new IllegalArgumentException("탈퇴 전에 종료해야 하는 거래 상태 " + status);
		}
		return rental;
	}

	private void assertChildren(Clothing clothing) {
		// 소프트 삭제된 옷과 다른 회원의 옷은 하위 행도 원래 값 그대로 남아야 한다.
		assertThat(colors(clothing)).containsExactly("BLACK");
		assertThat(periods(clothing)).containsExactly(now.toLocalDate().plusDays(10));
		assertThat(photos(clothing)).containsExactly(clothing.getTitle() + "-front.jpg", clothing.getTitle() + "-back.jpg");
	}

	private List<String> colors(Clothing clothing) {
		return jdbc.queryForList("SELECT color FROM clothing_colors WHERE clothing_id = ?", String.class, clothing.getId());
	}

	private List<LocalDate> periods(Clothing clothing) {
		return jdbc.queryForList("SELECT start_date FROM clothing_unavailable_periods WHERE clothing_id = ?",
				LocalDate.class, clothing.getId());
	}

	private List<String> photos(Clothing clothing) {
		return jdbc.queryForList("SELECT image_key FROM clothing_photos WHERE clothing_id = ? ORDER BY sort_order",
				String.class, clothing.getId());
	}

	private List<String> images(User uploader) {
		return jdbc.queryForList("SELECT image_key FROM images WHERE uploader_id = ?", String.class, uploader.getId());
	}

	private List<Map<String, Object>> history(Rental rental) {
		return jdbc.queryForList("SELECT * FROM rental_status_logs WHERE rental_id = ? ORDER BY id", rental.getId());
	}
}
