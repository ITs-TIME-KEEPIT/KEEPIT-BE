package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.MyClothingCardResponse;
import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.MyClothingListResponse;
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
import com.keepit.rental.exception.RentalException;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 내 옷 목록(#53)을 실제 MySQL(Testcontainers)에서 확인한다.
 * 지금 시각은 고정 Clock(2026-12-10 12:00 KST)이고, 대여 건은 대여 파트 코드(Rental.request)로 만든 뒤
 * 상태·응답 마감·받는 날·완료 시각만 SQL로 맞춘다(상태 전이 과정은 이 테스트의 관심이 아님).
 */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, MyClothingQueryService.class, ClothingListSupport.class,
		LocalFileUploader.class, MyClothingQueryServiceTest.FixedClockConfig.class})
@ActiveProfiles("test")
class MyClothingQueryServiceTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);
	private static final LocalDate TODAY = NOW.toLocalDate();
	private static final int MAPO = 14;
	private static final int PAGE = 20;

	/** 진행 중 거래로 보여야 하는 상태(테스트의 기대값). 대여 상태가 새로 생기면 분류 테스트가 실패해 알려 준다. */
	private static final Set<RentalStatus> EXPECTED_IN_PROGRESS = EnumSet.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);

	@TestConfiguration
	static class FixedClockConfig {

		@Bean
		Clock clock() {
			return Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
		}

	}

	@Autowired
	private TestEntityManager em;
	@Autowired
	private MyClothingQueryService service;

	private User owner;
	private User other;
	private Region mapo;
	private int seq;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-my-owner").nickname("내옷주인").build());
		other = em.persist(User.builder().kakaoId("k-my-other").nickname("남의옷주인").build());
		mapo = em.find(Region.class, MAPO);
		flushAndClear();
	}

	// ---- 준비 도우미 ----

	private Clothing persistClothing(User clothingOwner, String title) {
		Clothing clothing = em.persist(Clothing.builder()
				.owner(clothingOwner).region(mapo).title(title)
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		flushAndClear();
		return clothing;
	}

	private void persistPhoto(Clothing clothing, PhotoPart part, String key, int sortOrder) {
		em.persist(ClothingPhoto.builder().clothing(em.find(Clothing.class, clothing.getId())).photoPart(part)
				.imageKey(key).sortOrder(sortOrder).serverReceivedAt(NOW.minusDays(1)).build());
		flushAndClear();
	}

	/**
	 * 이 옷에 대여 건 하나를 만든다. 기간은 startDate부터 2일, 응답 마감은 expiresAt으로 맞춘다.
	 * completedAt이 있으면 완료 시각도 넣는다. 만든 대여 id를 돌려준다.
	 */
	private Long persistRental(Clothing clothing, RentalStatus status, LocalDate startDate,
			LocalDateTime expiresAt, LocalDateTime completedAt) {
		seq++;
		User borrower = em.persist(User.builder().kakaoId("k-my-borrower-" + seq).nickname("대여자" + seq).build());
		Rental rental = em.persist(Rental.request(em.find(Clothing.class, clothing.getId()), borrower,
				new RentalPeriod(startDate, startDate.plusDays(1)), TradeMethod.DIRECT, NOW.minusHours(1)));
		em.flush();
		nativeUpdate("update rentals set status = ?, expires_at = ? where id = ?",
				status.name(), expiresAt, rental.getId());
		if (completedAt != null) {
			nativeUpdate("update rentals set completed_at = ? where id = ?", completedAt, rental.getId());
		}
		flushAndClear();
		return rental.getId();
	}

	/** 기간·마감은 신경 쓰지 않는 대여 건(받는 날 12/20, 응답 마감은 신청 시각 + 48시간). */
	private Long persistRental(Clothing clothing, RentalStatus status) {
		return persistRental(clothing, status, LocalDate.of(2026, 12, 20), NOW.plusHours(47), null);
	}

	private void pause(Clothing clothing) {
		nativeUpdate("update clothes set status = 'PAUSED' where id = ?", clothing.getId());
		flushAndClear();
	}

	private void markDeleted(Clothing clothing) {
		nativeUpdate("update clothes set deleted_at = ? where id = ?", NOW.minusDays(1), clothing.getId());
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

	private List<MyClothingCardResponse> myCards() {
		return service.getMyList(owner.getId(), null, null, PAGE).content();
	}

	private MyClothingCardResponse cardOf(Clothing clothing) {
		return myCards().stream()
				.filter(card -> card.clothesId().equals(clothing.getId()))
				.findFirst()
				.orElseThrow();
	}

	private Statistics statistics() {
		return em.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
	}

	// ---- 목록 범위·순서·커서 ----

	@Test
	@DisplayName("로그인 회원의 옷만 최신 등록순으로 준다(남의 옷 제외)")
	void 내_옷만_최신순() {
		Clothing first = persistClothing(owner, "내 첫 옷");
		Clothing second = persistClothing(owner, "내 둘째 옷");
		persistClothing(other, "남의 옷");

		assertThat(myCards()).extracting(MyClothingCardResponse::clothesId)
				.containsExactly(second.getId(), first.getId());
	}

	@Test
	@DisplayName("상태 필터가 없으면 대여 가능·대여 중지를 모두 주고, 있으면 그 상태만 준다")
	void 상태_필터() {
		Clothing available = persistClothing(owner, "대여 가능 옷");
		Clothing paused = persistClothing(owner, "대여 중지 옷");
		pause(paused);

		assertThat(service.getMyList(owner.getId(), null, null, PAGE).content())
				.extracting(MyClothingCardResponse::clothesId, MyClothingCardResponse::status)
				.containsExactly(
						tuple(paused.getId(), ClothingStatus.PAUSED),
						tuple(available.getId(), ClothingStatus.AVAILABLE));
		assertThat(service.getMyList(owner.getId(), ClothingStatus.PAUSED, null, PAGE).content())
				.extracting(MyClothingCardResponse::clothesId).containsExactly(paused.getId());
		assertThat(service.getMyList(owner.getId(), ClothingStatus.AVAILABLE, null, PAGE).content())
				.extracting(MyClothingCardResponse::clothesId).containsExactly(available.getId());
	}

	@Test
	@DisplayName("삭제한 옷은 목록에 나오지 않는다")
	void 삭제_제외() {
		Clothing kept = persistClothing(owner, "남겨 둔 옷");
		Clothing deleted = persistClothing(owner, "삭제한 옷");
		markDeleted(deleted);

		assertThat(myCards()).extracting(MyClothingCardResponse::clothesId).containsExactly(kept.getId());
	}

	@Test
	@DisplayName("size개씩 나눠 주고, 다음 묶음은 nextCursor로 이어 받는다(마지막 묶음은 null·false)")
	void 커서() {
		Clothing c1 = persistClothing(owner, "옷 하나");
		Clothing c2 = persistClothing(owner, "옷 둘");
		Clothing c3 = persistClothing(owner, "옷 셋");

		MyClothingListResponse page1 = service.getMyList(owner.getId(), null, null, 2);
		assertThat(page1.content()).extracting(MyClothingCardResponse::clothesId)
				.containsExactly(c3.getId(), c2.getId());
		assertThat(page1.nextCursor()).isEqualTo(c2.getId());
		assertThat(page1.hasNext()).isTrue();

		MyClothingListResponse page2 = service.getMyList(owner.getId(), null, page1.nextCursor(), 2);
		assertThat(page2.content()).extracting(MyClothingCardResponse::clothesId).containsExactly(c1.getId());
		assertThat(page2.nextCursor()).isNull();
		assertThat(page2.hasNext()).isFalse();
	}

	@Test
	@DisplayName("올린 옷이 없으면 빈 목록과 nextCursor null·hasNext false")
	void 빈_목록() {
		persistClothing(other, "남의 옷");

		MyClothingListResponse response = service.getMyList(owner.getId(), null, null, PAGE);

		assertThat(response.content()).isEmpty();
		assertThat(response.nextCursor()).isNull();
		assertThat(response.hasNext()).isFalse();
	}

	@Test
	@DisplayName("대표 사진은 전면 사진 중 sort_order가 가장 작은 것이고, 전면 사진이 없으면 null")
	void 대표_사진() {
		Clothing withPhotos = persistClothing(owner, "사진 있는 옷");
		persistPhoto(withPhotos, PhotoPart.BACK, "clothes/back.jpg", 0);
		persistPhoto(withPhotos, PhotoPart.FRONT, "clothes/front-2.jpg", 2);
		persistPhoto(withPhotos, PhotoPart.FRONT, "clothes/front-1.jpg", 1);
		Clothing noFront = persistClothing(owner, "전면 없는 옷");
		persistPhoto(noFront, PhotoPart.LABEL, "clothes/label.jpg", 0);

		assertThat(cardOf(withPhotos).thumbnailUrl()).isEqualTo("/local-images/clothes/front-1.jpg");
		assertThat(cardOf(noFront).thumbnailUrl()).isNull();
	}

	// ---- 받은 신청 수·응답 마감 ----

	@Test
	@DisplayName("받은 신청 수는 대기 신청 중 응답 마감(같은 시각 포함)과 받는 날(오늘 포함)이 지나지 않은 것만 센다")
	void 받은_신청_수_경계() {
		Clothing clothing = persistClothing(owner, "신청 받은 옷");
		// 셈: 마감이 지금과 같음, 받는 날이 오늘
		persistRental(clothing, RentalStatus.REQUESTED, TODAY, NOW, null);
		persistRental(clothing, RentalStatus.REQUESTED, TODAY.plusDays(3), NOW.plusHours(20), null);
		// 안 셈: 마감이 1초 지남, 받는 날이 어제, 대기가 아닌 상태(마감·받는 날은 남아 있음)
		persistRental(clothing, RentalStatus.REQUESTED, TODAY.plusDays(5), NOW.minusSeconds(1), null);
		persistRental(clothing, RentalStatus.REQUESTED, TODAY.minusDays(1), NOW.plusHours(10), null);
		persistRental(clothing, RentalStatus.EXPIRED, TODAY.plusDays(7), NOW.plusHours(30), null);
		persistRental(clothing, RentalStatus.REJECTED, TODAY.plusDays(9), NOW.plusHours(30), null);

		MyClothingCardResponse card = cardOf(clothing);

		assertThat(card.receivedRequestCount()).isEqualTo(2);
		assertThat(card.pendingResponseDeadline()).isEqualTo(NOW);
	}

	@Test
	@DisplayName("수락 가능한 신청이 없으면 받은 신청 수 0, 응답 마감 null")
	void 받은_신청_없음() {
		Clothing clothing = persistClothing(owner, "신청 없는 옷");
		persistRental(clothing, RentalStatus.REQUESTED, TODAY.plusDays(2), NOW.minusHours(1), null);

		MyClothingCardResponse card = cardOf(clothing);

		assertThat(card.receivedRequestCount()).isZero();
		assertThat(card.pendingResponseDeadline()).isNull();
	}

	@Test
	@DisplayName("받은 신청 수에 들어가는 신청은 Rental.accept가 실제로 수락하는 신청과 같다")
	void 수락_판단과_일치() {
		// 경계 조합마다 옷을 하나씩 두고 대기 신청 1건을 단다(받는 날, 응답 마감)
		record Case(LocalDate startDate, LocalDateTime expiresAt) {
		}
		List<Case> cases = List.of(
				new Case(TODAY, NOW),
				new Case(TODAY, NOW.plusSeconds(1)),
				new Case(TODAY, NOW.minusSeconds(1)),
				new Case(TODAY.minusDays(1), NOW.plusHours(1)),
				new Case(TODAY.minusDays(1), NOW.minusSeconds(1)),
				new Case(TODAY.plusDays(1), NOW.plusHours(47)));
		Map<Long, Long> rentalIdByClothing = new LinkedHashMap<>();
		for (Case c : cases) {
			Clothing clothing = persistClothing(owner, "경계 옷 " + rentalIdByClothing.size());
			rentalIdByClothing.put(clothing.getId(),
					persistRental(clothing, RentalStatus.REQUESTED, c.startDate(), c.expiresAt(), null));
		}

		// 우리 쿼리가 센 결과를 먼저 받아 둔다(아래 accept가 엔티티 상태를 바꾸므로)
		Map<Long, Long> countedByClothing = new LinkedHashMap<>();
		myCards().forEach(card -> countedByClothing.put(card.clothesId(), card.receivedRequestCount()));

		// 같은 신청에 대여 파트의 수락 판단(Rental.accept)을 그대로 돌려 본다. 테스트가 끝나면 롤백된다.
		// RentalService.accept의 isReserved(진행 중 거래와 겹침)는 신청 단계에서 이미 막혀 대상에서 뺀다.
		List<String> mismatches = new ArrayList<>();
		rentalIdByClothing.forEach((clothingId, rentalId) -> {
			boolean accepted;
			try {
				em.find(Rental.class, rentalId).accept(NOW);
				accepted = true;
			} catch (RentalException e) {
				accepted = false;
			}
			long expected = accepted ? 1 : 0;
			if (countedByClothing.get(clothingId) != expected) {
				mismatches.add("clothing " + clothingId + ": counted " + countedByClothing.get(clothingId)
						+ ", accept " + accepted);
			}
		});

		assertThat(mismatches).isEmpty();
		// 목록은 최신순이라 cases의 역순: (내일, +47h) 셈, 어제 2건·마감 1초 지남 안 셈, (오늘, +1초)·(오늘, 지금) 셈
		assertThat(countedByClothing.values()).containsExactly(1L, 0L, 0L, 0L, 1L, 1L);
	}

	// ---- 진행 중 거래·완료 ----

	@ParameterizedTest(name = "{0}")
	@EnumSource(RentalStatus.class)
	@DisplayName("진행 중 거래는 수락 이후 반납 확인 전(ACCEPTED~RETURNED)만 들어간다")
	void 진행_중_분류(RentalStatus status) {
		Clothing clothing = persistClothing(owner, "분류 옷");
		persistRental(clothing, status, LocalDate.of(2026, 12, 20), NOW.plusHours(47), null);

		List<InProgressRental> rentals = cardOf(clothing).inProgressRentals();

		if (EXPECTED_IN_PROGRESS.contains(status)) {
			assertThat(rentals).containsExactly(
					new InProgressRental(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21)));
		} else {
			assertThat(rentals).isEmpty();
		}
	}

	@Test
	@DisplayName("진행 중 거래가 여러 건이면 전부 시작일 순으로 주고, 없으면 빈 목록")
	void 진행_중_여러_건() {
		Clothing busy = persistClothing(owner, "거래 많은 옷");
		persistRental(busy, RentalStatus.ACCEPTED, LocalDate.of(2026, 12, 30), NOW.plusHours(47), null);
		persistRental(busy, RentalStatus.RECEIVED, LocalDate.of(2026, 12, 15), NOW.plusHours(47), null);
		persistRental(busy, RentalStatus.RETURNED, LocalDate.of(2026, 12, 20), NOW.plusHours(47), null);
		Clothing idle = persistClothing(owner, "거래 없는 옷");

		assertThat(cardOf(busy).inProgressRentals()).containsExactly(
				new InProgressRental(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16)),
				new InProgressRental(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21)),
				new InProgressRental(LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 31)));
		assertThat(cardOf(idle).inProgressRentals()).isEmpty();
	}

	@Test
	@DisplayName("lastCompletedAt은 완료된 거래 중 가장 최근 완료 시각이고, 완료 거래가 없으면 null")
	void 최근_완료_시각() {
		Clothing done = persistClothing(owner, "완료 거래 있는 옷");
		persistRental(done, RentalStatus.COMPLETED, LocalDate.of(2026, 11, 20), NOW.minusDays(25),
				LocalDateTime.of(2026, 11, 22, 10, 0));
		persistRental(done, RentalStatus.COMPLETED, LocalDate.of(2026, 12, 1), NOW.minusDays(12),
				LocalDateTime.of(2026, 12, 5, 9, 30));
		Clothing notDone = persistClothing(owner, "완료 거래 없는 옷");
		persistRental(notDone, RentalStatus.RETURNED);

		assertThat(cardOf(done).lastCompletedAt()).isEqualTo(LocalDateTime.of(2026, 12, 5, 9, 30));
		assertThat(cardOf(notDone).lastCompletedAt()).isNull();
	}

	@Test
	@DisplayName("한 묶음 안에서 옷마다 대여 정보가 섞이지 않는다")
	void 옷끼리_섞이지_않음() {
		Clothing requested = persistClothing(owner, "신청만 있는 옷");
		persistRental(requested, RentalStatus.REQUESTED);
		persistRental(requested, RentalStatus.REQUESTED, TODAY.plusDays(4), NOW.plusHours(5), null);
		Clothing trading = persistClothing(owner, "거래 중인 옷");
		persistRental(trading, RentalStatus.HANDED_OVER, LocalDate.of(2026, 12, 11), NOW.minusDays(2), null);
		persistRental(trading, RentalStatus.COMPLETED, LocalDate.of(2026, 11, 1), NOW.minusDays(40),
				LocalDateTime.of(2026, 11, 3, 18, 0));

		MyClothingCardResponse requestedCard = cardOf(requested);
		assertThat(requestedCard.receivedRequestCount()).isEqualTo(2);
		assertThat(requestedCard.pendingResponseDeadline()).isEqualTo(NOW.plusHours(5));
		assertThat(requestedCard.inProgressRentals()).isEmpty();
		assertThat(requestedCard.lastCompletedAt()).isNull();

		MyClothingCardResponse tradingCard = cardOf(trading);
		assertThat(tradingCard.receivedRequestCount()).isZero();
		assertThat(tradingCard.pendingResponseDeadline()).isNull();
		assertThat(tradingCard.inProgressRentals()).containsExactly(
				new InProgressRental(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 12)));
		assertThat(tradingCard.lastCompletedAt()).isEqualTo(LocalDateTime.of(2026, 11, 3, 18, 0));
	}

	// ---- 쿼리 수 ----

	@Test
	@DisplayName("쿼리는 옷 개수와 상관없이 한 묶음에 4번이고, 빈 묶음이면 1번이다")
	void 쿼리_수_고정() {
		Clothing single = persistClothing(owner, "한 벌");
		persistPhoto(single, PhotoPart.FRONT, "clothes/single.jpg", 0);
		persistRental(single, RentalStatus.ACCEPTED);
		Statistics statistics = statistics();

		statistics.clear();
		service.getMyList(owner.getId(), null, null, 1);
		long onePage = statistics.getPrepareStatementCount();

		for (int i = 0; i < 2; i++) {
			Clothing more = persistClothing(owner, "여러 벌 " + i);
			persistPhoto(more, PhotoPart.FRONT, "clothes/more-" + i + ".jpg", 0);
			persistRental(more, RentalStatus.REQUESTED);
			persistRental(more, RentalStatus.COMPLETED, LocalDate.of(2026, 11, 1), NOW.minusDays(40),
					LocalDateTime.of(2026, 11, 3, 18, 0));
		}
		statistics.clear();
		service.getMyList(owner.getId(), null, null, PAGE);
		long threePage = statistics.getPrepareStatementCount();

		statistics.clear();
		service.getMyList(other.getId(), null, null, PAGE);
		long emptyPage = statistics.getPrepareStatementCount();

		assertThat(onePage).isEqualTo(4);
		assertThat(threePage).isEqualTo(4);
		assertThat(emptyPage).isEqualTo(1);
	}

}
