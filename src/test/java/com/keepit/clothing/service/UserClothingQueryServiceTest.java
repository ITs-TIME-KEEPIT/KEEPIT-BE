package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.dto.UserClothingCardResponse;
import com.keepit.clothing.dto.UserClothingListResponse;
import com.keepit.clothing.dto.UserClothingTab;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
 * 프로필 올린 옷 목록(#54)을 실제 MySQL(Testcontainers)에서 확인한다.
 * 탭 기준(피그마, 기획 확인 대기): 대여 가능 = AVAILABLE이고 진행 중 거래 없음 / 대여 중지·거래 중 = PAUSED이거나 진행 중 거래 있음.
 * 대여 건은 대여 파트 코드(Rental.request)로 만든 뒤 상태만 SQL로 바꾼다.
 */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, UserClothingQueryService.class, ClothingListSupport.class,
		LocalFileUploader.class})
@ActiveProfiles("test")
class UserClothingQueryServiceTest {

	private static final int MAPO = 14;
	private static final int PAGE = 20;
	private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2026, 12, 6, 10, 0);

	/** 대여 가능한 옷을 UNAVAILABLE 탭으로 보내는 거래 상태(테스트의 기대값, 진행 중 거래). */
	private static final Set<RentalStatus> EXPECTED_IN_PROGRESS = EnumSet.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);

	@Autowired
	private TestEntityManager em;
	@Autowired
	private UserClothingQueryService service;

	private User owner;
	private User other;
	private Region mapo;
	private int seq;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-user-clothes-owner").nickname("프로필주인").build());
		other = em.persist(User.builder().kakaoId("k-user-clothes-other").nickname("다른회원").build());
		mapo = em.find(Region.class, MAPO);
		flushAndClear();
	}

	// ---- 준비 도우미 ----

	private Clothing persistClothing(User clothingOwner, String title) {
		Clothing clothing = em.persist(Clothing.builder()
				.owner(clothingOwner).region(mapo).title(title)
				.category(ClothingCategory.DRESS).size(ClothingSize.M).totalLength(new BigDecimal("105.0"))
				.rentalFee(25000).deliveryAvailable(true).deliveryFee(3500)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		flushAndClear();
		return clothing;
	}

	/** 이 옷에 대여 건 하나를 만들고 상태를 바꿔 둔다. 기간은 startDate부터 2일. */
	private void persistRental(Clothing clothing, RentalStatus status, LocalDate startDate) {
		seq++;
		User borrower = em.persist(User.builder().kakaoId("k-user-clothes-borrower-" + seq)
				.nickname("대여자" + seq).build());
		Rental rental = em.persist(Rental.request(em.find(Clothing.class, clothing.getId()), borrower,
				new RentalPeriod(startDate, startDate.plusDays(1)), TradeMethod.DIRECT, REQUESTED_AT));
		em.flush();
		nativeUpdate("update rentals set status = ? where id = ?", status.name(), rental.getId());
		flushAndClear();
	}

	private void persistRental(Clothing clothing, RentalStatus status) {
		persistRental(clothing, status, LocalDate.of(2026, 12, 20).plusDays(seq * 5L));
	}

	private void persistPhoto(Clothing clothing, PhotoPart part, String key, int sortOrder) {
		em.persist(ClothingPhoto.builder().clothing(em.find(Clothing.class, clothing.getId())).photoPart(part)
				.imageKey(key).sortOrder(sortOrder).serverReceivedAt(REQUESTED_AT).build());
		flushAndClear();
	}

	private void pause(Clothing clothing) {
		nativeUpdate("update clothes set status = 'PAUSED' where id = ?", clothing.getId());
		flushAndClear();
	}

	private void markDeleted(Clothing clothing) {
		nativeUpdate("update clothes set deleted_at = ? where id = ?", REQUESTED_AT, clothing.getId());
		flushAndClear();
	}

	private void nativeUpdate(String sql, Object... params) {
		var query = em.getEntityManager().createNativeQuery(sql);
		for (int i = 0; i < params.length; i++) {
			query.setParameter(i + 1, params[i]);
		}
		query.executeUpdate();
	}

	private void flushAndClear() {
		em.flush();
		em.clear();
	}

	private List<Long> idsIn(UserClothingTab tab) {
		return service.getUserList(owner.getId(), tab, null, PAGE).content().stream()
				.map(UserClothingCardResponse::clothesId)
				.toList();
	}

	/** 탭을 size개씩 끝까지 넘겨 모든 옷 id를 모은다. */
	private List<Long> allIdsIn(UserClothingTab tab, int size) {
		List<Long> ids = new ArrayList<>();
		Long cursor = null;
		do {
			UserClothingListResponse page = service.getUserList(owner.getId(), tab, cursor, size);
			page.content().forEach(card -> ids.add(card.clothesId()));
			cursor = page.nextCursor();
		} while (cursor != null);
		return ids;
	}

	// ---- 탭 분류 ----

	@Test
	@DisplayName("탭 분류: 대여 가능이면서 진행 중 거래가 있는 옷, 대여 중지 옷은 진행 중 거래와 상관없이 UNAVAILABLE 탭")
	void 탭_분류_행렬() {
		Clothing availableIdle = persistClothing(owner, "대여 가능, 거래 없음");
		Clothing availableTrading = persistClothing(owner, "대여 가능, 거래 중");
		persistRental(availableTrading, RentalStatus.ACCEPTED);
		Clothing pausedIdle = persistClothing(owner, "대여 중지, 거래 없음");
		pause(pausedIdle);
		Clothing pausedTrading = persistClothing(owner, "대여 중지, 거래 중");
		persistRental(pausedTrading, RentalStatus.RETURNED);
		pause(pausedTrading);
		Clothing availableRequestedOnly = persistClothing(owner, "대여 가능, 대기 신청만");
		persistRental(availableRequestedOnly, RentalStatus.REQUESTED);
		Clothing availableCompletedOnly = persistClothing(owner, "대여 가능, 완료 거래만");
		persistRental(availableCompletedOnly, RentalStatus.COMPLETED);

		assertThat(idsIn(UserClothingTab.AVAILABLE)).containsExactly(
				availableCompletedOnly.getId(), availableRequestedOnly.getId(), availableIdle.getId());
		assertThat(idsIn(UserClothingTab.UNAVAILABLE)).containsExactly(
				pausedTrading.getId(), pausedIdle.getId(), availableTrading.getId());
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(RentalStatus.class)
	@DisplayName("대여 가능 옷은 진행 중(ACCEPTED~RETURNED) 거래가 있을 때만 UNAVAILABLE 탭으로 간다")
	void 거래_상태별_탭(RentalStatus status) {
		Clothing clothing = persistClothing(owner, "분류 옷");
		persistRental(clothing, status);

		UserClothingTab expected = EXPECTED_IN_PROGRESS.contains(status)
				? UserClothingTab.UNAVAILABLE : UserClothingTab.AVAILABLE;
		UserClothingTab other = expected == UserClothingTab.AVAILABLE
				? UserClothingTab.UNAVAILABLE : UserClothingTab.AVAILABLE;

		assertThat(idsIn(expected)).containsExactly(clothing.getId());
		assertThat(idsIn(other)).isEmpty();
	}

	// ---- 개수와 목록 ----

	@Test
	@DisplayName("탭 개수는 각 탭을 끝까지 넘긴 목록 수와 같고, 두 탭은 겹치지 않으며 합치면 미삭제 옷 전체다")
	void 개수와_목록_일치() {
		Set<Long> all = new HashSet<>();
		for (int i = 0; i < 7; i++) {
			Clothing clothing = persistClothing(owner, "옷 " + i);
			all.add(clothing.getId());
			switch (i % 4) {
				case 1 -> persistRental(clothing, RentalStatus.HANDED_OVER);
				case 2 -> pause(clothing);
				case 3 -> persistRental(clothing, RentalStatus.REQUESTED);
				default -> {
				}
			}
		}
		Clothing deleted = persistClothing(owner, "삭제한 옷");
		markDeleted(deleted);
		persistClothing(other, "남의 옷");

		List<Long> availableIds = allIdsIn(UserClothingTab.AVAILABLE, 2);
		List<Long> unavailableIds = allIdsIn(UserClothingTab.UNAVAILABLE, 2);
		UserClothingListResponse first = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, 2);

		// i % 4 기준 대여 가능 = 0·3·4번(3벌), 대여 중지·거래 중 = 1·2·5·6번(4벌)
		assertThat(first.availableCount()).isEqualTo(availableIds.size()).isEqualTo(3);
		assertThat(first.unavailableCount()).isEqualTo(unavailableIds.size()).isEqualTo(4);
		assertThat(availableIds).doesNotContainAnyElementsOf(unavailableIds);
		Set<Long> union = new HashSet<>(availableIds);
		union.addAll(unavailableIds);
		assertThat(union).isEqualTo(all);
	}

	@Test
	@DisplayName("탭 개수는 어느 탭·어느 묶음을 불러도 같게 매번 준다")
	void 개수는_매번() {
		for (int i = 0; i < 3; i++) {
			persistClothing(owner, "가능 옷 " + i);
		}
		Clothing paused = persistClothing(owner, "중지 옷");
		pause(paused);

		UserClothingListResponse firstPage = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, 1);
		UserClothingListResponse nextPage = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE,
				firstPage.nextCursor(), 1);
		UserClothingListResponse otherTab = service.getUserList(owner.getId(), UserClothingTab.UNAVAILABLE, null, 1);

		for (UserClothingListResponse page : List.of(firstPage, nextPage, otherTab)) {
			assertThat(page.availableCount()).isEqualTo(3);
			assertThat(page.unavailableCount()).isEqualTo(1);
		}
	}

	@Test
	@DisplayName("삭제한 옷과 다른 회원의 옷은 목록과 개수 모두에서 빠진다")
	void 삭제_남의옷_제외() {
		Clothing kept = persistClothing(owner, "남겨 둔 옷");
		Clothing deleted = persistClothing(owner, "삭제한 옷");
		markDeleted(deleted);
		Clothing deletedTrading = persistClothing(owner, "삭제한 거래 옷");
		persistRental(deletedTrading, RentalStatus.COMPLETED);
		markDeleted(deletedTrading);
		persistClothing(other, "남의 옷");

		UserClothingListResponse response = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, PAGE);

		assertThat(response.content()).extracting(UserClothingCardResponse::clothesId).containsExactly(kept.getId());
		assertThat(response.availableCount()).isEqualTo(1);
		assertThat(response.unavailableCount()).isZero();
	}

	@Test
	@DisplayName("없는 회원이면 빈 목록과 개수 0(회원 확인은 하지 않음)")
	void 없는_회원() {
		persistClothing(owner, "다른 사람 옷");

		UserClothingListResponse response = service.getUserList(999_999L, UserClothingTab.AVAILABLE, null, PAGE);

		assertThat(response.content()).isEmpty();
		assertThat(response.nextCursor()).isNull();
		assertThat(response.hasNext()).isFalse();
		assertThat(response.availableCount()).isZero();
		assertThat(response.unavailableCount()).isZero();
	}

	// ---- 커서·카드 ----

	@Test
	@DisplayName("탭 안에서 size개씩 최신순으로 나눠 주고, 마지막 묶음은 nextCursor null·hasNext false")
	void 커서() {
		Clothing c1 = persistClothing(owner, "옷 하나");
		Clothing paused = persistClothing(owner, "중지 옷");
		pause(paused);
		Clothing c2 = persistClothing(owner, "옷 둘");
		Clothing c3 = persistClothing(owner, "옷 셋");

		UserClothingListResponse page1 = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, 2);
		assertThat(page1.content()).extracting(UserClothingCardResponse::clothesId)
				.containsExactly(c3.getId(), c2.getId());
		assertThat(page1.nextCursor()).isEqualTo(c2.getId());
		assertThat(page1.hasNext()).isTrue();

		UserClothingListResponse page2 = service.getUserList(owner.getId(), UserClothingTab.AVAILABLE,
				page1.nextCursor(), 2);
		assertThat(page2.content()).extracting(UserClothingCardResponse::clothesId).containsExactly(c1.getId());
		assertThat(page2.nextCursor()).isNull();
		assertThat(page2.hasNext()).isFalse();
	}

	@Test
	@DisplayName("카드는 홈 카드 필드 전부와 status, 시작일 순 inProgressRentals를 준다")
	void 카드_필드() {
		Clothing clothing = persistClothing(owner, "하객룩 원피스");
		persistPhoto(clothing, PhotoPart.FRONT, "clothes/front.jpg", 0);
		persistRental(clothing, RentalStatus.RECEIVED, LocalDate.of(2026, 12, 28));
		persistRental(clothing, RentalStatus.ACCEPTED, LocalDate.of(2026, 12, 14));
		Clothing created = em.find(Clothing.class, clothing.getId());

		UserClothingCardResponse card = service.getUserList(owner.getId(), UserClothingTab.UNAVAILABLE, null, PAGE)
				.content().get(0);

		assertThat(card.clothesId()).isEqualTo(clothing.getId());
		assertThat(card.thumbnailUrl()).isEqualTo("/local-images/clothes/front.jpg");
		assertThat(card.title()).isEqualTo("하객룩 원피스");
		assertThat(card.category()).isEqualTo(ClothingCategory.DRESS);
		assertThat(card.size()).isEqualTo(ClothingSize.M);
		assertThat(card.region()).isEqualTo(RegionResponse.from(mapo));
		assertThat(card.rentalFee()).isEqualTo(25000);
		assertThat(card.laundryBy()).isEqualTo(LaundryBy.BORROWER);
		assertThat(card.deliveryAvailable()).isTrue();
		assertThat(card.createdAt()).isEqualTo(created.getCreatedAt());
		assertThat(card.status()).isEqualTo(ClothingStatus.AVAILABLE);
		assertThat(card.inProgressRentals()).containsExactly(
				new InProgressRental(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15)),
				new InProgressRental(LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29)));
	}

	// ---- 쿼리 수 ----

	@Test
	@DisplayName("쿼리는 옷 개수와 상관없이 한 묶음에 4번이고, 빈 묶음이면 2번이다(회원 조회 없음)")
	void 쿼리_수_고정() {
		Clothing single = persistClothing(owner, "한 벌");
		persistPhoto(single, PhotoPart.FRONT, "clothes/single.jpg", 0);
		Statistics statistics = em.getEntityManager().getEntityManagerFactory()
				.unwrap(SessionFactory.class).getStatistics();

		statistics.clear();
		service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, PAGE);
		long onePage = statistics.getPrepareStatementCount();

		for (int i = 0; i < 2; i++) {
			Clothing more = persistClothing(owner, "여러 벌 " + i);
			persistPhoto(more, PhotoPart.FRONT, "clothes/more-" + i + ".jpg", 0);
			persistRental(more, RentalStatus.COMPLETED);
		}
		statistics.clear();
		service.getUserList(owner.getId(), UserClothingTab.AVAILABLE, null, PAGE);
		long threePage = statistics.getPrepareStatementCount();

		statistics.clear();
		service.getUserList(owner.getId(), UserClothingTab.UNAVAILABLE, null, PAGE);
		long emptyPage = statistics.getPrepareStatementCount();

		assertThat(onePage).isEqualTo(4);
		assertThat(threePage).isEqualTo(4);
		assertThat(emptyPage).isEqualTo(2);
	}

}
