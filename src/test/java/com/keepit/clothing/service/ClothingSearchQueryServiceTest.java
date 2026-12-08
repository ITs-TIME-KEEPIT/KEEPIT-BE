package com.keepit.clothing.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.dto.ClothingCardResponse;
import com.keepit.clothing.dto.ClothingListResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.region.entity.Region;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 홈 목록 필터·검색(#56)과 결과 개수를 실제 MySQL(Testcontainers)에서 확인한다.
 * 목록은 끝까지 넘겨 모은 id로, 개수는 count로 확인해 두 결과가 같은 조건을 쓰는지 함께 본다.
 */
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClothingQueryService.class, LocalFileUploader.class})
@ActiveProfiles("test")
class ClothingSearchQueryServiceTest {

	private static final int MAPO = 14;
	private static final int OTHER_REGION = 1;
	private static final int SMALL_PAGE = 2;

	@Autowired
	private TestEntityManager em;
	@Autowired
	private ClothingQueryService queryService;

	private User owner;
	private Region mapo;
	private Region otherRegion;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-search").nickname("검색주인").build());
		mapo = em.find(Region.class, MAPO);
		otherRegion = em.find(Region.class, OTHER_REGION);
		assertThat(otherRegion).isNotNull();
	}

	// ---- 준비 ----

	private Clothing clothing(String title, ClothingCategory category, ClothingSize size, int rentalFee, Region region,
			Color... colors) {
		Clothing clothing = em.persist(Clothing.builder()
				.owner(owner).region(region).title(title)
				.category(category).size(size).totalLength(new BigDecimal("60.0"))
				.rentalFee(rentalFee).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		for (Color color : colors) {
			em.persist(new ClothingColor(clothing, color));
		}
		return clothing;
	}

	private Clothing top(String title) {
		return clothing(title, ClothingCategory.TOP, ClothingSize.M, 10000, mapo);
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

	private static ClothingSearchCondition condition(ClothingCategory category, Integer regionId, List<ClothingSize> sizes,
			List<Color> colors, Integer minFee, Integer maxFee, String keyword) {
		return new ClothingSearchCondition(category, regionId, sizes, colors, minFee, maxFee, keyword);
	}

	private static ClothingSearchCondition keyword(String keyword) {
		return condition(null, null, null, null, null, null, keyword);
	}

	/** 작은 묶음으로 끝까지 넘겨 모은 id(목록 순서 그대로). 같은 id가 두 번 나오면 그대로 담긴다. */
	private List<Long> allIds(ClothingSearchCondition condition) {
		List<Long> ids = new ArrayList<>();
		Long cursor = null;
		do {
			ClothingListResponse batch = queryService.getList(condition, cursor, SMALL_PAGE);
			batch.content().forEach(card -> ids.add(card.clothesId()));
			cursor = batch.nextCursor();
		} while (cursor != null);
		return ids;
	}

	/** 목록(끝까지)과 개수가 같은 옷을 가리키는지 확인하고 목록 id를 돌려준다. */
	private List<Long> listAndCount(ClothingSearchCondition condition) {
		List<Long> ids = allIds(condition);
		assertThat(queryService.count(condition).count()).as("목록과 개수 일치").isEqualTo(ids.size());
		return ids;
	}

	// ---- 기본 조건·일치 ----

	@Test
	@DisplayName("조건 없음이면 대여 가능·미삭제 옷 전체를 최신순으로 주고, 개수도 같다")
	void 조건_없음() {
		Clothing first = top("첫 옷");
		Clothing second = top("둘째 옷");
		Clothing third = top("셋째 옷");
		Clothing paused = top("대여 중지 옷");
		Clothing deleted = top("삭제된 옷");
		em.flush();
		nativeUpdate("update clothes set status = 'PAUSED' where id = ?", paused.getId());
		nativeUpdate("update clothes set deleted_at = ? where id = ?", LocalDateTime.of(2026, 12, 8, 10, 0),
				deleted.getId());
		flushAndClear();

		assertThat(listAndCount(ClothingSearchCondition.empty()))
				.containsExactly(third.getId(), second.getId(), first.getId());
		assertThat(listAndCount(keyword("옷"))).as("검색해도 대여 중지·삭제 옷은 빠진다")
				.containsExactly(third.getId(), second.getId(), first.getId());
	}

	@Test
	@DisplayName("여러 조건에서 작은 묶음으로 끝까지 넘긴 목록 수와 개수가 같고 중복이 없다")
	void 목록_개수_일치() {
		for (int i = 0; i < 7; i++) {
			ClothingCategory category = i % 2 == 0 ? ClothingCategory.TOP : ClothingCategory.DRESS;
			ClothingSize size = i % 3 == 0 ? ClothingSize.S : ClothingSize.L;
			Region region = i % 4 == 0 ? otherRegion : mapo;
			clothing("원피스 셔츠 " + i, category, size, 5000 * (i + 1), region, Color.BLACK, Color.values()[i + 1]);
		}
		clothing("가방", ClothingCategory.ACC, ClothingSize.FREE, 8000, mapo, Color.BLACK);
		flushAndClear();

		List<ClothingSearchCondition> conditions = List.of(
				ClothingSearchCondition.empty(),
				condition(ClothingCategory.TOP, null, null, null, null, null, null),
				condition(null, MAPO, null, null, null, null, null),
				condition(null, null, List.of(ClothingSize.S, ClothingSize.L), null, null, null, null),
				condition(null, null, null, List.of(Color.BLACK, Color.WHITE), null, null, null),
				condition(null, null, null, null, 10000, 25000, null),
				condition(ClothingCategory.DRESS, MAPO, List.of(ClothingSize.L), List.of(Color.BLACK), 0,
						40000, "셔츠"));
		for (ClothingSearchCondition condition : conditions) {
			List<Long> ids = listAndCount(condition);
			assertThat(ids).as("중복 없음: %s", condition).doesNotHaveDuplicates();
		}
		assertThat(listAndCount(ClothingSearchCondition.empty())).hasSize(8);
		assertThat(listAndCount(condition(null, null, null, List.of(Color.BLACK, Color.WHITE), null, null, null)))
				.as("두 색 모두 있는 옷도 한 번만").hasSize(8);
	}

	// ---- 필터별 ----

	@Test
	@DisplayName("대여료는 최소·최대 모두 포함하고, 한쪽만 보내도 된다")
	void 가격_경계() {
		Clothing below = clothing("9999원", ClothingCategory.TOP, ClothingSize.M, 9999, mapo);
		Clothing min = clothing("10000원", ClothingCategory.TOP, ClothingSize.M, 10000, mapo);
		Clothing max = clothing("20000원", ClothingCategory.TOP, ClothingSize.M, 20000, mapo);
		Clothing above = clothing("20001원", ClothingCategory.TOP, ClothingSize.M, 20001, mapo);
		flushAndClear();

		assertThat(listAndCount(condition(null, null, null, null, 10000, 20000, null)))
				.containsExactly(max.getId(), min.getId());
		assertThat(listAndCount(condition(null, null, null, null, 10000, null, null)))
				.containsExactly(above.getId(), max.getId(), min.getId());
		assertThat(listAndCount(condition(null, null, null, null, null, 9999, null)))
				.containsExactly(below.getId());
		assertThat(listAndCount(condition(null, null, null, null, 20000, 20000, null)))
				.as("최소와 최대가 같으면 그 값만").containsExactly(max.getId());
	}

	@Test
	@DisplayName("사이즈는 정확 일치이고, 사이즈를 고르면 FREE로 저장된 잡화는 빠진다(잡화 아닌 FREE 옷은 포함)")
	void 사이즈_잡화_제외() {
		Clothing small = clothing("S 셔츠", ClothingCategory.TOP, ClothingSize.S, 10000, mapo);
		Clothing medium = clothing("M 셔츠", ClothingCategory.TOP, ClothingSize.M, 10000, mapo);
		Clothing freeTop = clothing("프리 셔츠", ClothingCategory.TOP, ClothingSize.FREE, 10000, mapo);
		Clothing bag = clothing("가방", ClothingCategory.ACC, ClothingSize.FREE, 10000, mapo);
		flushAndClear();

		assertThat(listAndCount(condition(null, null, List.of(ClothingSize.S, ClothingSize.FREE), null, null, null,
				null))).containsExactly(freeTop.getId(), small.getId());
		assertThat(listAndCount(condition(null, null, List.of(ClothingSize.M), null, null, null, null)))
				.containsExactly(medium.getId());
		assertThat(listAndCount(ClothingSearchCondition.empty())).as("사이즈를 안 고르면 잡화도 포함")
				.contains(bag.getId());
		assertThat(listAndCount(condition(ClothingCategory.ACC, null, List.of(ClothingSize.FREE), null, null, null,
				null))).as("잡화 카테고리에 사이즈를 고르면 빈 결과").isEmpty();
	}

	@Test
	@DisplayName("컬러는 고른 색 중 하나라도 있으면 포함하고, 여러 색이 맞아도 한 번만 나온다")
	void 컬러_OR_중복_없음() {
		Clothing blackNavy = clothing("블랙 네이비", ClothingCategory.TOP, ClothingSize.M, 10000, mapo,
				Color.BLACK, Color.NAVY);
		Clothing navy = clothing("네이비", ClothingCategory.TOP, ClothingSize.M, 10000, mapo, Color.NAVY);
		clothing("레드", ClothingCategory.TOP, ClothingSize.M, 10000, mapo, Color.RED);
		clothing("색 없음", ClothingCategory.TOP, ClothingSize.M, 10000, mapo);
		flushAndClear();

		assertThat(listAndCount(condition(null, null, null, List.of(Color.BLACK, Color.NAVY), null, null, null)))
				.containsExactly(navy.getId(), blackNavy.getId());
		assertThat(listAndCount(condition(null, null, null, List.of(Color.BLACK), null, null, null)))
				.containsExactly(blackNavy.getId());
	}

	@Test
	@DisplayName("지역은 고른 지역만, 없는 지역 id면 빈 결과와 0")
	void 지역() {
		Clothing inMapo = top("마포 옷");
		Clothing inOther = clothing("다른 지역 옷", ClothingCategory.TOP, ClothingSize.M, 10000, otherRegion);
		flushAndClear();

		assertThat(listAndCount(condition(null, MAPO, null, null, null, null, null)))
				.containsExactly(inMapo.getId());
		assertThat(listAndCount(condition(null, OTHER_REGION, null, null, null, null, null)))
				.containsExactly(inOther.getId());
		assertThat(listAndCount(condition(null, Integer.MAX_VALUE, null, null, null, null, null))).isEmpty();
	}

	@Test
	@DisplayName("필터끼리는 AND: 모든 조건을 만족하는 옷만 남는다")
	void 필터_AND() {
		Clothing match = clothing("검정 원피스", ClothingCategory.DRESS, ClothingSize.M, 15000, mapo, Color.BLACK);
		clothing("검정 원피스 다른 지역", ClothingCategory.DRESS, ClothingSize.M, 15000, otherRegion, Color.BLACK);
		clothing("검정 원피스 큰 사이즈", ClothingCategory.DRESS, ClothingSize.L, 15000, mapo, Color.BLACK);
		clothing("검정 원피스 비싼", ClothingCategory.DRESS, ClothingSize.M, 30000, mapo, Color.BLACK);
		clothing("흰 원피스", ClothingCategory.DRESS, ClothingSize.M, 15000, mapo, Color.WHITE);
		clothing("검정 셔츠", ClothingCategory.TOP, ClothingSize.M, 15000, mapo, Color.BLACK);
		clothing("검정 치마", ClothingCategory.DRESS, ClothingSize.M, 15000, mapo, Color.BLACK);
		flushAndClear();

		assertThat(listAndCount(condition(ClothingCategory.DRESS, MAPO, List.of(ClothingSize.M),
				List.of(Color.BLACK), 10000, 20000, "원피스"))).containsExactly(match.getId());
	}

	// ---- 검색어 ----

	@Test
	@DisplayName("검색어는 제목 포함 검색이고, %·_·!는 와일드카드가 아니라 글자로 찾는다")
	void 검색어_이스케이프() {
		Clothing percent = top("100% 실크 블라우스");
		top("1000 실크 블라우스");
		Clothing underscore = top("a_b 티셔츠");
		top("axb 티셔츠");
		Clothing bang = top("세일! 니트");
		top("세일 니트");
		flushAndClear();

		assertThat(listAndCount(keyword("100%"))).containsExactly(percent.getId());
		assertThat(listAndCount(keyword("a_b"))).containsExactly(underscore.getId());
		assertThat(listAndCount(keyword("일!"))).containsExactly(bang.getId());
		assertThat(listAndCount(keyword("%"))).containsExactly(percent.getId());
		assertThat(listAndCount(keyword("실크"))).hasSize(2);
	}

	@Test
	@DisplayName("검색어는 앞뒤 공백을 빼고 찾고, 공백뿐이면 조건 없음이다")
	void 검색어_공백() {
		Clothing shirt = top("린넨 셔츠");
		Clothing knit = top("울 니트");
		flushAndClear();

		assertThat(listAndCount(keyword("  셔츠  "))).containsExactly(shirt.getId());
		assertThat(listAndCount(keyword("   "))).containsExactly(knit.getId(), shirt.getId());
		assertThat(listAndCount(keyword("없는 단어"))).isEmpty();
	}

	// ---- 쿼리 수 ----

	@Test
	@DisplayName("필터를 모두 걸어도 목록은 2번(빈 묶음 1번), 개수는 1번 쿼리한다")
	void 쿼리_수_고정() {
		for (int i = 0; i < 3; i++) {
			Clothing dress = clothing("검정 원피스 " + i, ClothingCategory.DRESS, ClothingSize.M, 15000, mapo,
					Color.BLACK, Color.NAVY);
			em.persist(ClothingPhoto.builder().clothing(dress).photoPart(PhotoPart.FRONT)
					.imageKey("clothes/front-" + i + ".jpg").sortOrder(0)
					.serverReceivedAt(LocalDateTime.of(2026, 12, 8, 10, 0)).build());
		}
		flushAndClear();
		ClothingSearchCondition all = condition(ClothingCategory.DRESS, MAPO, List.of(ClothingSize.M),
				List.of(Color.BLACK, Color.NAVY), 10000, 20000, "원피스");
		Statistics statistics = em.getEntityManager().getEntityManagerFactory()
				.unwrap(SessionFactory.class).getStatistics();

		statistics.clear();
		ClothingListResponse list = queryService.getList(all, null, 20);
		long listQueries = statistics.getPrepareStatementCount();

		statistics.clear();
		queryService.getList(keyword("없는 단어"), null, 20);
		long emptyQueries = statistics.getPrepareStatementCount();

		statistics.clear();
		long count = queryService.count(all).count();
		long countQueries = statistics.getPrepareStatementCount();

		assertThat(list.content()).hasSize(3);
		assertThat(list.content()).extracting(ClothingCardResponse::thumbnailUrl).doesNotContainNull();
		assertThat(list.content()).extracting(card -> card.region().sigungu()).containsOnly("마포구");
		assertThat(count).isEqualTo(3);
		assertThat(listQueries).as("옷+지역 1번, 대표 사진 1번").isEqualTo(2);
		assertThat(emptyQueries).isEqualTo(1);
		assertThat(countQueries).isEqualTo(1);
	}

}
