package com.keepit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingColorId;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.global.config.JpaConfig;
import com.keepit.holiday.entity.Holiday;
import com.keepit.notification.entity.Notification;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.entity.PushDeliveryTask;
import com.keepit.notification.entity.PushDevice;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPhoto;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.report.entity.DamageClaim;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.entity.ReportType;
import com.keepit.review.entity.Review;
import com.keepit.review.entity.ReviewKeyword;
import com.keepit.review.entity.ReviewKeywordId;
import com.keepit.review.entity.ReviewSatisfaction;
import com.keepit.user.entity.RefreshToken;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserRole;
import com.keepit.user.entity.UserStatus;
import jakarta.persistence.Column;
import jakarta.persistence.PersistenceException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Flyway가 적용한 스키마 위에서 Entity 매핑을 검증한다.
 * (컨텍스트 기동 시 ddl-auto: validate로 컬럼 타입·누락 검증, 이후 실제 insert/select와 제약조건 검증)
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class})
@ActiveProfiles("test")
class EntityMappingTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 6, 12, 0);

	@Autowired
	private TestEntityManager em;
	@Autowired
	private JdbcTemplate jdbc;

	private User owner;
	private User borrower;
	private Clothing clothing;
	private Rental rental;

	@BeforeEach
	void setUp() {
		owner = em.persist(user("kakao-owner", "소유자"));
		borrower = em.persist(user("kakao-borrower", "대여자"));
		Region region = em.persist(Region.builder().sido("테스트").sigungu("테스트구").open(true).build());
		clothing = em.persist(Clothing.builder()
				.owner(owner)
				.region(region)
				.title("트위드 자켓")
				.category(ClothingCategory.OUTER)
				.size(ClothingSize.M)
				.totalLength(new BigDecimal("65.5"))
				.rentalFee(15000)
				.deliveryAvailable(true)
				.deliveryFee(3000)
				.laundryBy(LaundryBy.BORROWER)
				.laundryMethod(LaundryMethod.DRY_CLEAN)
				.build());
		rental = em.persist(Rental.builder()
				.clothing(clothing)
				.owner(owner)
				.borrower(borrower)
				.startDate(LocalDate.of(2026, 11, 10))
				.endDate(LocalDate.of(2026, 11, 12))
				.tradeMethod(TradeMethod.DELIVERY)
				.appliedRentalFee(15000)
				.appliedDeliveryFee(3000)
				.appliedLaundryBy(LaundryBy.BORROWER)
				.appliedLaundryMethod(LaundryMethod.DRY_CLEAN)
				.rulesAgreedAt(NOW)
				.requestedAt(NOW)
				.expiresAt(NOW.plusHours(24))
				.build());
	}

	@Test
	@DisplayName("모든 Entity를 저장·조회할 수 있고 created_at/updated_at이 자동 기록된다")
	void persistAllEntities() {
		Report report = em.persist(Report.builder()
				.rental(rental).reporter(owner).type(ReportType.DAMAGE_WASHABLE).content("얼룩이 생겼어요").build());
		Review review = em.persist(Review.builder()
				.rental(rental).writer(borrower).target(owner).satisfaction(ReviewSatisfaction.BEST).build());

		em.persist(new ClothingColor(clothing, Color.NAVY));
		em.persist(ClothingPhoto.builder().clothing(clothing).photoPart(PhotoPart.FRONT)
				.imageKey("clothes/1/front.jpg").sortOrder(0).serverReceivedAt(NOW).build());
		em.persist(ClothingUnavailablePeriod.builder().clothing(clothing)
				.startDate(LocalDate.of(2026, 12, 24)).endDate(LocalDate.of(2026, 12, 26)).build());
		em.persist(RentalPhoto.builder().rental(rental).uploader(owner).stage(RentalPhotoStage.HANDOVER)
				.photoPart(PhotoPart.DEFECT).imageKey("rentals/1/handover.jpg").sortOrder(0)
				.serverReceivedAt(NOW).build());
		em.persist(RentalStatusLog.builder().rental(rental).toStatus(RentalStatus.REQUESTED)
				.actorType(ActorType.BORROWER).actor(borrower).build());
		em.persist(RentalStatusLog.builder().rental(rental).fromStatus(RentalStatus.REQUESTED)
				.toStatus(RentalStatus.EXPIRED).actorType(ActorType.SYSTEM).build());
		em.persist(Notification.builder().user(owner).rental(rental).type(NotificationType.REQUEST_ARRIVED).build());
		em.persist(Notification.builder().user(owner).type(NotificationType.ADMIN_STATUS_CHANGED).build());
		em.persist(DamageClaim.builder().report(report).claimAmount(20000).build());
		em.persist(new ReviewKeyword(review, "친절해요"));
		em.persist(RefreshToken.builder().user(owner).tokenHash("a".repeat(64)).expiresAt(NOW.plusDays(14)).build());
		em.persist(Holiday.builder().name("설날").startDate(LocalDate.of(2027, 2, 6))
				.endDate(LocalDate.of(2027, 2, 9)).deliveryCutoffDate(LocalDate.of(2027, 2, 3)).build());
		em.flush();
		em.clear();

		Rental foundRental = em.find(Rental.class, rental.getId());
		assertThat(foundRental.getStatus()).isEqualTo(RentalStatus.REQUESTED);
		assertThat(foundRental.getClothing().getId()).isEqualTo(clothing.getId());
		assertThat(foundRental.getCreatedAt()).isNotNull();
		assertThat(foundRental.getUpdatedAt()).isNotNull();

		Clothing foundClothing = em.find(Clothing.class, clothing.getId());
		assertThat(foundClothing.getTotalLength()).isEqualByComparingTo("65.5");
		assertThat(foundClothing.getShoulderWidth()).isNull();

		ClothingColor color = em.find(ClothingColor.class, new ClothingColorId(clothing.getId(), Color.NAVY));
		assertThat(color.getColor()).isEqualTo(Color.NAVY);
		assertThat(color.getCreatedAt()).isNotNull();

		ReviewKeyword keyword = em.find(ReviewKeyword.class, new ReviewKeywordId(review.getId(), "친절해요"));
		assertThat(keyword.getKeyword()).isEqualTo("친절해요");

		Report foundReport = em.find(Report.class, report.getId());
		assertThat(foundReport.getStatus()).isEqualTo(ReportStatus.RECEIVED);

		User foundOwner = em.find(User.class, owner.getId());
		assertThat(foundOwner.getRole()).isEqualTo(UserRole.USER);
		assertThat(foundOwner.getStatus()).isEqualTo(UserStatus.ACTIVE);
	}

	@Test
	@DisplayName("탈퇴 회원은 카카오 ID가 NULL인 상태로 저장하고 조회할 수 있다")
	void mapsNullableKakaoIdForDeletedUsers() throws NoSuchFieldException {
		// DB가 NULL을 허용해도 JPA가 먼저 저장을 막지 않도록 매핑을 확인한다.
		assertThat(User.class.getDeclaredField("kakaoId").getAnnotation(Column.class).nullable()).isTrue();

		// 탈퇴 처리 로직과 따로 검증하기 위해 개인 정보가 없는 탈퇴 회원을 직접 구성한다.
		User deleted = User.builder().build();
		ReflectionTestUtils.setField(deleted, "status", UserStatus.DELETED);
		ReflectionTestUtils.setField(deleted, "deletedAt", NOW);
		Long id = em.persistAndFlush(deleted).getId();
		em.clear();

		User saved = em.find(User.class, id);
		assertThat(saved.getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(saved.getKakaoId()).isNull();
	}

	@Test
	@DisplayName("UserDeleteReasonRecord는 기타 사유 500자와 탈퇴 날짜를 그대로 읽는다")
	void mapsUserDeleteReasonRecord() {
		// JPA가 잘못된 컬럼에 쓰고 같은 컬럼을 읽어도 통과하는 일을 막기 위해 SQL로 저장한다.
		String detail = "가".repeat(500);
		jdbc.update("""
				INSERT INTO user_delete_reasons (reason_code, reason_detail, deleted_on)
				VALUES ('ETC', ?, ?)
				""", detail, NOW.toLocalDate());

		// 같은 트랜잭션에서 방금 저장한 행을 엔티티 속성으로 조회한다.
		Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		Object[] saved = em.getEntityManager().createQuery("""
				SELECT r.reasonCode, r.reasonDetail, r.deletedOn FROM UserDeleteReasonRecord r WHERE r.id = :id
				""", Object[].class).setParameter("id", id).getSingleResult();
		assertThat(saved[0]).hasToString("ETC");
		assertThat(saved[1]).isEqualTo(detail);
		assertThat(saved[2]).isEqualTo(NOW.toLocalDate());
	}

	@Test
	@DisplayName("FileDeletionTask는 파일 키와 시도 횟수, 재시도·중단 시각을 구분해 읽는다")
	void mapsFileDeletionTask() {
		// 각 시각을 다르게 저장해 컬럼이 뒤바뀌거나 마이크로초가 유실되는지 확인한다.
		LocalDateTime nextAttemptAt = NOW.plusMinutes(80);
		LocalDateTime stoppedAt = nextAttemptAt.plusNanos(123_456_000);
		jdbc.update("""
				INSERT INTO file_deletion_tasks
				    (image_key, attempt_count, next_attempt_at, stopped_at, created_at, updated_at)
				VALUES ('profile/A.jpg', 5, ?, ?, ?, ?)
				""", nextAttemptAt, stoppedAt, NOW, stoppedAt.plusSeconds(1));

		// 재시도 대상에서 제외된 작업도 중단 시각을 포함해 조회할 수 있어야 한다.
		Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		Object[] saved = em.getEntityManager().createQuery("""
				SELECT t.imageKey, t.attemptCount, t.nextAttemptAt, t.stoppedAt, t.createdAt, t.updatedAt
				FROM FileDeletionTask t WHERE t.id = :id
				""", Object[].class).setParameter("id", id).getSingleResult();
		assertThat(saved).containsExactly("profile/A.jpg", 5, nextAttemptAt, stoppedAt, NOW, stoppedAt.plusSeconds(1));
	}

	@Test
	@DisplayName("푸시 기기와 발송 작업의 연관관계와 초기 상태를 저장하고 조회한다")
	void mapsPushDeviceAndDeliveryTask() {
		// 실제 스키마에 2048자 ASCII 토큰과 해당 기기로 보낼 알림의 발송 작업을 저장한다.
		String token = "a".repeat(2047) + "Z";
		LocalDateTime registeredAt = NOW.withNano(123_456_000);
		LocalDateTime nextAttemptAt = registeredAt.plusSeconds(1);
		Notification notification = em.persist(
				Notification.builder().user(owner).rental(rental).type(NotificationType.REQUEST_ARRIVED).build());
		PushDevice device = em.persist(PushDevice.create(owner, token, registeredAt));
		PushDeliveryTask task = em.persistAndFlush(PushDeliveryTask.create(notification, device, nextAttemptAt));
		em.clear();

		// DB에서 다시 읽어 기기의 소유자와 등록 정보, 생성·수정 시각을 확인한다.
		PushDevice foundDevice = em.find(PushDevice.class, device.getId());
		assertThat(foundDevice.getUser().getId()).isEqualTo(owner.getId());
		assertThat(foundDevice.getToken()).isEqualTo(token);
		assertThat(foundDevice.getLastRegisteredAt()).isEqualTo(registeredAt);
		assertThat(foundDevice.getCreatedAt()).isNotNull();
		assertThat(foundDevice.getUpdatedAt()).isNotNull();

		// 발송 작업은 알림과 기기를 참조하고, 아직 시도하지 않은 상태로 저장되어야 한다.
		PushDeliveryTask foundTask = em.find(PushDeliveryTask.class, task.getId());
		assertThat(foundTask.getNotification().getId()).isEqualTo(notification.getId());
		assertThat(foundTask.getPushDevice().getId()).isEqualTo(device.getId());
		assertThat(foundTask.getAttemptCount()).isZero();
		assertThat(foundTask.getNextAttemptAt()).isEqualTo(nextAttemptAt);
		assertThat(foundTask.getStoppedAt()).isNull();
		assertThat(foundTask.getLastErrorCode()).isNull();
		assertThat(foundTask.getCreatedAt()).isNotNull();
		assertThat(foundTask.getUpdatedAt()).isNotNull();
	}

	@Test
	@DisplayName("새 회원의 기본 지역은 서울 마포구이며 프로필을 수정해도 유지된다")
	void userKeepsTheDefaultRegionAfterProfileUpdate() {
		// 지역을 지정하지 않고 저장한 뒤 다시 조회해 DB 기본값이 지역 엔티티로 매핑되는지 확인한다.
		Long userId = em.persistAndFlush(User.builder().kakaoId("default-region").build()).getId();
		em.clear();
		User user = em.find(User.class, userId);
		Region region = user.getRegion();
		assertThat(region).isNotNull();
		assertThat(region.getId()).isEqualTo(14);
		assertThat(region.getSido()).isEqualTo("서울");
		assertThat(region.getSigungu()).isEqualTo("마포구");

		// 프로필 변경이 DB에 반영된 뒤에도 같은 지역이 연결되어 있는지 확인한다.
		user.completeProfile("마포회원", "01012345678", null);
		em.flush();
		em.clear();
		User updatedUser = em.find(User.class, userId);
		assertThat(updatedUser.getNickname()).isEqualTo("마포회원");
		assertThat(updatedUser.getRegion().getId()).isEqualTo(14);
	}

	@Test
	void userAgreementColumnsAreNullableDatetimeWithMicrosecondPrecision() {
		// Flyway가 두 동의 컬럼을 마이크로초 정밀도의 nullable DATETIME으로 만들었는지 확인한다.
		var columns = jdbc.query("""
				SELECT COLUMN_NAME, DATA_TYPE, DATETIME_PRECISION, IS_NULLABLE
				FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'users'
				  AND column_name IN ('terms_agreed_at', 'privacy_agreed_at')
				""", (row, index) -> tuple(row.getString("COLUMN_NAME"), row.getString("DATA_TYPE"),
				row.getInt("DATETIME_PRECISION"), row.getString("IS_NULLABLE")));
		assertThat(columns).containsExactlyInAnyOrder(
				tuple("terms_agreed_at", "datetime", 6, "YES"),
				tuple("privacy_agreed_at", "datetime", 6, "YES"));

		// 등록을 마치지 않은 새 회원은 DB에서 조회해도 두 동의 시각이 비어 있어야 한다.
		Long userId = em.persistAndFlush(User.builder().kakaoId("pending-agreements").build()).getId();
		em.clear();
		User pending = em.find(User.class, userId);
		assertThat(pending.getTermsAgreedAt()).isNull();
		assertThat(pending.getPrivacyAgreedAt()).isNull();
	}

	@Test
	void recordsBothRequiredAgreementsAtTheSuppliedTime() {
		// 이미 저장된 회원에 마이크로초가 포함된 고정 시각으로 두 동의를 기록한다.
		User pending = em.persistAndFlush(User.builder().kakaoId("record-agreements").build());
		LocalDateTime agreedAt = NOW.withNano(123_456_000);
		pending.recordRequiredAgreements(agreedAt);
		em.flush();
		em.clear();

		// 영속성 컨텍스트를 비운 뒤 DB에서 읽어 두 값과 마이크로초가 보존됐는지 확인한다.
		User saved = em.find(User.class, pending.getId());
		assertThat(saved.getTermsAgreedAt()).isEqualTo(agreedAt);
		assertThat(saved.getPrivacyAgreedAt()).isEqualTo(agreedAt);
	}

	@Test
	@DisplayName("enum은 VARCHAR 컬럼에 상수 이름 문자열로 저장된다")
	void enumStoredAsName() {
		em.flush();

		Object status = em.getEntityManager()
				.createNativeQuery("SELECT status FROM rentals WHERE id = :id")
				.setParameter("id", rental.getId())
				.getSingleResult();
		Object laundryMethod = em.getEntityManager()
				.createNativeQuery("SELECT laundry_method FROM clothes WHERE id = :id")
				.setParameter("id", clothing.getId())
				.getSingleResult();

		assertThat(status).isEqualTo("REQUESTED");
		assertThat(laundryMethod).isEqualTo("DRY_CLEAN");
	}

	@Test
	@DisplayName("시스템 액터의 상태 로그와 대여 무관 알림은 FK를 null로 저장할 수 있다")
	void nullableForeignKeys() {
		RentalStatusLog log = em.persistFlushFind(RentalStatusLog.builder().rental(rental)
				.fromStatus(RentalStatus.REQUESTED).toStatus(RentalStatus.EXPIRED).actorType(ActorType.SYSTEM).build());
		Notification notification = em.persistFlushFind(
				Notification.builder().user(owner).type(NotificationType.ADMIN_STATUS_CHANGED).build());

		assertThat(log.getActor()).isNull();
		assertThat(notification.getRental()).isNull();
		assertThat(notification.isRead()).isFalse();
	}

	@Test
	@DisplayName("같은 kakao_id로 사용자를 중복 저장할 수 없다")
	void duplicateKakaoId() {
		em.flush();

		assertThatThrownBy(() -> em.persistAndFlush(user("kakao-owner", "다른닉네임")))
				.isInstanceOf(PersistenceException.class);
	}

	@Test
	@DisplayName("닉네임 고유 인덱스는 앞뒤 공백을 제거하고 대소문자를 구분하며 빈 닉네임은 허용한다")
	void nicknameIndexDistinguishesCaseAfterTrimming() {
		// 닉네임이 비어 있는 회원과 대소문자만 다른 회원은 모두 저장할 수 있다.
		em.persist(user("nickname-null", null));
		em.persist(user("nickname-empty", ""));
		em.persist(user("nickname-spaces", "   "));
		em.persist(user("nickname-capitalized", "  Mint  "));
		em.persistAndFlush(user("nickname-lowercase", "mint"));

		// 등록 서비스가 사용하는 고유 인덱스 이름과 기존 컬럼의 정렬 규칙을 확인한다.
		assertThat(jdbc.queryForObject("""
				SELECT NON_UNIQUE FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = 'users' AND index_name = 'uk_users_nickname'
				""", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("""
				SELECT COLLATION_NAME FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'nickname'
				""", String.class)).isEqualTo("utf8mb4_unicode_ci");

		// 앞뒤 공백을 제외하고 대소문자까지 같으면 중복이다.
		assertThatThrownBy(() -> em.persistAndFlush(user("nickname-duplicate", "Mint")))
				.isInstanceOf(PersistenceException.class);
	}

	@Test
	@DisplayName("같은 시도와 시군구로 지역을 중복 저장할 수 없다")
	void duplicateRegion() {
		em.flush();

		assertThatThrownBy(() -> em.persistAndFlush(
				Region.builder().sido("테스트").sigungu("테스트구").open(false).build()))
				.isInstanceOf(PersistenceException.class);
	}

	@Test
	@DisplayName("refresh token은 사용자당 1개만 저장할 수 있다")
	void duplicateRefreshTokenPerUser() {
		em.persistAndFlush(RefreshToken.builder().user(owner).tokenHash("a".repeat(64)).expiresAt(NOW).build());

		assertThatThrownBy(() -> em.persistAndFlush(
				RefreshToken.builder().user(owner).tokenHash("b".repeat(64)).expiresAt(NOW).build()))
				.isInstanceOf(PersistenceException.class);
	}

	@Test
	@DisplayName("같은 대여 건에 같은 작성자가 리뷰를 두 번 남길 수 없다")
	void duplicateReviewPerWriter() {
		em.persistAndFlush(Review.builder()
				.rental(rental).writer(borrower).target(owner).satisfaction(ReviewSatisfaction.GOOD).build());

		assertThatThrownBy(() -> em.persistAndFlush(Review.builder()
				.rental(rental).writer(borrower).target(owner).satisfaction(ReviewSatisfaction.BAD).build()))
				.isInstanceOf(PersistenceException.class);
	}

	@Test
	@DisplayName("복합 PK Entity는 저장 전에는 신규, 저장 후에는 기존 Entity로 판단된다")
	void compositeKeyIsNew() {
		ClothingColor color = new ClothingColor(clothing, Color.BLACK);
		assertThat(color.isNew()).isTrue();

		em.persistAndFlush(color);

		assertThat(color.isNew()).isFalse();
	}

	private static User user(String kakaoId, String nickname) {
		return User.builder().kakaoId(kakaoId).nickname(nickname).build();
	}

}
