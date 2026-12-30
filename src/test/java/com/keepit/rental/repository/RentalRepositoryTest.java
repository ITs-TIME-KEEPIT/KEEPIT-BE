package com.keepit.rental.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.config.JpaConfig;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.test.context.ActiveProfiles;

/**
 * 직접 작성한 JPQL 쿼리가 실제 MySQL(Testcontainers)에서 의도대로 동작하는지 확인한다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, RentalSupportRepository.class})
@ActiveProfiles("test")
class RentalRepositoryTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 14, 10, 0);

	@Autowired
	private TestEntityManager em;
	@Autowired
	private RentalRepository rentalRepository;
	@Autowired
	private RentalSupportRepository supportRepository;

	private User owner;
	private User otherOwner;
	private User borrower;
	private Clothing dress;
	private Clothing jacket;
	private Clothing othersClothing;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-owner").nickname("주인").build());
		otherOwner = em.persist(User.builder().kakaoId("k-other").nickname("다른주인").build());
		borrower = em.persist(User.builder().kakaoId("k-borrower").nickname("대여자").build());
		Region region = em.persist(Region.builder().sido("테스트").sigungu("테스트구").open(true).build());
		dress = em.persist(clothing(owner, region, "원피스"));
		jacket = em.persist(clothing(owner, region, "자켓"));
		othersClothing = em.persist(clothing(otherOwner, region, "남의 옷"));
	}

	private static Clothing clothing(User owner, Region region, String title) {
		return Clothing.builder()
				.owner(owner).region(region).title(title)
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build();
	}

	private Rental rental(Clothing clothing, int startDay, int endDay, LocalDateTime requestedAt) {
		RentalPeriod period = new RentalPeriod(LocalDate.of(2026, 11, startDay), LocalDate.of(2026, 11, endDay));
		return em.persist(Rental.request(clothing, borrower, period, TradeMethod.DIRECT, requestedAt));
	}

	@Test
	void 받은_신청은_내_옷의_신청만_최신순으로_가져온다() {
		Rental older = rental(dress, 20, 21, NOW);
		Rental newer = rental(jacket, 22, 23, NOW.plusHours(1));
		rental(othersClothing, 20, 21, NOW.plusHours(2));
		em.flush();
		em.clear();

		List<Rental> result = rentalRepository.findReceivedRequests(owner.getId(), null, null);

		assertThat(result).extracting(Rental::getId).containsExactly(newer.getId(), older.getId());
	}

	@Test
	void 받은_신청은_옷과_상태로_거를_수_있다() {
		Rental dressRequested = rental(dress, 20, 21, NOW);
		Rental dressAccepted = rental(dress, 25, 26, NOW);
		dressAccepted.accept(NOW);
		rental(jacket, 20, 21, NOW);
		em.flush();
		em.clear();

		assertThat(rentalRepository.findReceivedRequests(owner.getId(), dress.getId(), null))
				.extracting(Rental::getId).containsExactlyInAnyOrder(dressRequested.getId(), dressAccepted.getId());
		assertThat(rentalRepository.findReceivedRequests(owner.getId(), dress.getId(), RentalStatus.ACCEPTED))
				.extracting(Rental::getId).containsExactly(dressAccepted.getId());
	}

	@Test
	void 받은_신청은_옷과_신청자를_한_번에_가져온다() {
		rental(dress, 20, 21, NOW);
		em.flush();
		em.clear();

		Rental found = rentalRepository.findReceivedRequests(owner.getId(), null, null).get(0);

		// fetch join이 빠지면 지연 로딩 프록시라 false가 된다 (목록에서 건마다 추가 쿼리 = N+1)
		assertThat(Hibernate.isInitialized(found.getClothing())).isTrue();
		assertThat(Hibernate.isInitialized(found.getBorrower())).isTrue();
	}

	@Test
	void 같은_옷의_특정_상태_대여만_가져온다() {
		Rental requested = rental(dress, 20, 21, NOW);
		Rental accepted = rental(dress, 25, 26, NOW);
		accepted.accept(NOW);
		rental(jacket, 20, 21, NOW).accept(NOW);
		em.flush();
		em.clear();

		assertThat(rentalRepository.findAllByClothingIdAndStatusIn(dress.getId(), EnumSet.of(RentalStatus.ACCEPTED)))
				.extracting(Rental::getId).containsExactly(accepted.getId());
		assertThat(rentalRepository.findAllByClothingIdAndStatusIn(dress.getId(), EnumSet.of(RentalStatus.REQUESTED)))
				.extracting(Rental::getId).containsExactly(requested.getId());
	}

	@Test
	void 불가_기간은_그_옷의_것만_기간으로_바꿔_가져온다() {
		em.persist(ClothingUnavailablePeriod.builder().clothing(dress)
				.startDate(LocalDate.of(2026, 12, 24)).endDate(LocalDate.of(2026, 12, 26)).build());
		em.persist(ClothingUnavailablePeriod.builder().clothing(jacket)
				.startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 1)).build());
		em.flush();
		em.clear();

		assertThat(supportRepository.findUnavailablePeriods(dress.getId()))
				.containsExactly(new RentalPeriod(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 26)));
	}

	@Test
	void 옷_행을_잠그며_조회할_수_있다() {
		em.flush();
		em.clear();

		assertThat(supportRepository.findClothingForUpdate(dress.getId()))
				.get().extracting(Clothing::getTitle).isEqualTo("원피스");
	}

	@Test
	void 빌린_거래는_내가_신청한_것만_최신순이고_옷_지역_주인을_함께_가져온다() {
		User stranger = em.persist(User.builder().kakaoId("k-stranger").nickname("남").build());
		Rental older = rental(dress, 20, 21, NOW);
		Rental newer = rental(othersClothing, 22, 23, NOW.plusHours(1));
		em.persist(Rental.request(jacket, stranger,
				new RentalPeriod(LocalDate.of(2026, 11, 25), LocalDate.of(2026, 11, 26)), TradeMethod.DIRECT, NOW));
		em.flush();
		em.clear();

		List<Rental> result = rentalRepository.findBorrowedFirstPage(borrower.getId(), PageRequest.ofSize(20))
				.getContent();

		assertThat(result).extracting(Rental::getId).containsExactly(newer.getId(), older.getId());
		assertThat(Hibernate.isInitialized(result.get(0).getClothing().getRegion())).isTrue();
		assertThat(Hibernate.isInitialized(result.get(0).getOwner())).isTrue();
	}

	@Test
	void 빌린_거래의_다음_묶음은_커서보다_id가_작은_것만_온다() {
		Rental first = rental(dress, 20, 21, NOW);
		Rental second = rental(othersClothing, 22, 23, NOW.plusHours(1));
		Rental third = rental(jacket, 25, 26, NOW.plusHours(2));
		em.flush();
		em.clear();

		Slice<Rental> page = rentalRepository.findBorrowedAfterCursor(borrower.getId(), third.getId(),
				PageRequest.ofSize(1));

		// 커서로 보낸 건은 빠지고, 묶음 크기보다 남은 게 많으면 다음 묶음이 있다고 알려준다.
		assertThat(page.getContent()).extracting(Rental::getId).containsExactly(second.getId());
		assertThat(page.hasNext()).isTrue();
		assertThat(rentalRepository.findBorrowedAfterCursor(borrower.getId(), first.getId(), PageRequest.ofSize(1))
				.hasNext()).isFalse();
	}

	@Test
	void 빌려준_거래는_내_옷의_거래만_최신순이고_신청_시각이_같으면_나중_건이_먼저다() {
		Rental older = rental(dress, 20, 21, NOW);
		Rental newer = rental(jacket, 22, 23, NOW.plusHours(1));
		Rental sameTimeLater = rental(dress, 25, 26, NOW.plusHours(1));
		rental(othersClothing, 20, 21, NOW.plusHours(2));
		em.flush();
		em.clear();

		List<Rental> result = rentalRepository.findLentFirstPage(owner.getId(), PageRequest.ofSize(20)).getContent();

		// id 내림차순이고, 신청 시각이 같은 두 건도 나중에 만든 쪽이 먼저 온다
		assertThat(result).extracting(Rental::getId)
				.containsExactly(sameTimeLater.getId(), newer.getId(), older.getId());
		assertThat(Hibernate.isInitialized(result.get(0).getBorrower())).isTrue();
	}

	@Test
	void 빌려준_거래의_다음_묶음도_커서를_따른다() {
		Rental older = rental(dress, 20, 21, NOW);
		Rental newer = rental(jacket, 22, 23, NOW.plusHours(1));
		em.flush();
		em.clear();

		Slice<Rental> page = rentalRepository.findLentAfterCursor(owner.getId(), newer.getId(), PageRequest.ofSize(20));

		assertThat(page.getContent()).extracting(Rental::getId).containsExactly(older.getId());
		assertThat(page.hasNext()).isFalse();
	}

	@Test
	void 만료_대상은_기한이_지난_신청만_오래된_순서로_묶음만큼_가져온다() {
		// 응답 기한은 신청 시각 + 48시간이다.
		Rental oldest = rental(dress, 20, 21, NOW.minusDays(5));
		Rental older = rental(jacket, 22, 23, NOW.minusDays(4));
		Rental justOverdue = rental(dress, 25, 26, NOW.minusDays(3));
		// 기한이 아직 남은 신청
		rental(jacket, 27, 28, NOW);
		// 기한은 지났지만 이미 수락된 거래
		Rental accepted = rental(dress, 29, 30, NOW.minusDays(5));
		accepted.accept(NOW.minusDays(5));
		em.flush();
		em.clear();

		List<Long> result = rentalRepository.findOverdueRequestIds(
				RentalStatus.REQUESTED, NOW, PageRequest.of(0, 2));

		// 기한이 오래 지난 두 건만, 아직 남은 신청과 수락된 거래는 빠진다
		assertThat(result).containsExactly(oldest.getId(), older.getId());
		assertThat(result).doesNotContain(justOverdue.getId(), accepted.getId());
	}

}
