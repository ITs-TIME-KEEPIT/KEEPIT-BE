package com.keepit.report.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.TestcontainersConfiguration;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.config.JpaConfig;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.user.entity.User;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 신고가 실제 MySQL(Testcontainers)에 저장되는지 확인한다.
 * 특히 상세 내용은 선택 항목이라 V10 마이그레이션으로 NULL을 허용했는지 여기서 드러난다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class})
@ActiveProfiles("test")
class ReportRepositoryTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 20, 10, 0);

	@Autowired
	private TestEntityManager em;
	@Autowired
	private ReportRepository reportRepository;

	private User owner;
	private User borrower;
	private Rental rental;

	@BeforeEach
	void setUp() {
		owner = em.persist(User.builder().kakaoId("k-owner").nickname("주인").build());
		borrower = em.persist(User.builder().kakaoId("k-borrower").nickname("대여자").build());
		Region region = em.persist(Region.builder().sido("테스트").sigungu("테스트구").open(true).build());
		Clothing clothing = em.persist(Clothing.builder()
				.owner(owner).region(region).title("원피스")
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		RentalPeriod period = new RentalPeriod(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23));
		rental = em.persist(Rental.request(clothing, borrower, period, TradeMethod.DIRECT, NOW));
	}

	@Test
	void 상세_내용_없이도_신고가_저장된다() {
		Report saved = reportRepository.save(Report.builder()
				.rental(rental).reporter(borrower).type(ReportType.NO_SHOW).content(null).build());
		em.flush();
		em.clear();

		Report found = reportRepository.findById(saved.getId()).orElseThrow();
		assertThat(found.getContent()).isNull();
		assertThat(found.getType()).isEqualTo(ReportType.NO_SHOW);
		// 접수만 하고 운영자 처리는 아직 없는 상태로 저장된다.
		assertThat(found.getStatus()).isEqualTo(ReportStatus.RECEIVED);
		assertThat(found.getAdminNote()).isNull();
		assertThat(found.getResolvedAt()).isNull();
		assertThat(found.getCreatedAt()).isNotNull();
	}

	@Test
	void 상세_내용과_신고자가_그대로_저장된다() {
		Report saved = reportRepository.save(Report.builder()
				.rental(rental).reporter(owner).type(ReportType.DAMAGE_UNWEARABLE)
				.content("소매 안쪽이 찢어져 있어요").build());
		em.flush();
		em.clear();

		Report found = reportRepository.findById(saved.getId()).orElseThrow();
		assertThat(found.getContent()).isEqualTo("소매 안쪽이 찢어져 있어요");
		assertThat(found.getReporter().getId()).isEqualTo(owner.getId());
		assertThat(found.getRental().getId()).isEqualTo(rental.getId());
	}

	@Test
	void 한_거래에_신고가_여러_건_쌓인다() {
		reportRepository.save(Report.builder()
				.rental(rental).reporter(borrower).type(ReportType.DELAY).content(null).build());
		reportRepository.save(Report.builder()
				.rental(rental).reporter(owner).type(ReportType.DAMAGE_WASHABLE).content("얼룩이 있어요").build());
		em.flush();
		em.clear();

		List<Report> all = reportRepository.findAll();
		assertThat(all).hasSize(2)
				.extracting(Report::getType)
				.containsExactlyInAnyOrder(ReportType.DELAY, ReportType.DAMAGE_WASHABLE);
	}

}
