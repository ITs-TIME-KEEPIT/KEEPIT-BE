package com.keepit.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.config.ClockConfig;
import com.keepit.global.config.JpaConfig;
import com.keepit.global.exception.BaseException;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.UserProfileResponse;
import com.keepit.user.entity.User;
import com.keepit.user.exception.UserErrorCode;
import com.keepit.user.fixture.DeletedUserFixture;
import com.keepit.user.repository.ProfileQueryRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, JpaConfig.class, ClockConfig.class, ProfileService.class,
		ProfileQueryRepository.class, ImageFileStorage.class, LocalFileUploader.class})
@ActiveProfiles("test")
class ProfileServiceQueryTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);
	private static final String PHONE = "010-1234-5678";

	@Autowired private TestEntityManager em;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private ProfileService service;

	// 조회는 실제 DB로 검증하고, 등록에만 쓰는 인증 의존성은 대체한다.
	@MockitoBean private JwtTokenProvider jwtTokenProvider;
	@MockitoBean private LoginTokenService loginTokenService;

	@Test
	@DisplayName("내가 올린 대여 가능·대여 중지 옷만 세고 삭제한 옷과 다른 회원의 옷은 제외한다")
	void countsAllUndeletedClothesOwnedByTheMember() {
		// 삭제 여부와 소유자가 다른 옷을 준비해 대여 상태가 집계에 영향을 주지 않는지 확인한다.
		User member = persistUser("profile-owner", "프로필주인");
		User other = persistUser("profile-other", "다른주인");
		persistClothing(member, "대여 가능 옷");
		persistClothing(member, "대여 중지 옷").changeStatus(ClothingStatus.PAUSED);
		persistClothing(member, "삭제한 옷").delete(NOW);
		persistClothing(other, "다른 회원 옷");
		flushAndClear();

		assertThat(service.getMyProfile(member.getId()).clothesCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("빌린 거래와 빌려준 거래의 진행 중·완료 건만 세고 옷이 삭제된 완료 건도 포함한다")
	void countsRentalActivityFromBothSides() {
		User member = persistUser("profile-member", "조회회원");
		User other = persistUser("profile-lender", "상대회원");
		User unrelated = persistUser("profile-unrelated", "별도회원");
		Clothing lent = persistClothing(member, "빌려준 옷");
		Clothing borrowed = persistClothing(other, "빌린 옷");
		Clothing deleted = persistClothing(member, "거래 후 삭제한 옷");

		// 진행 중 네 상태를 양쪽 역할로 나누고 완료는 양쪽에 한 건씩 준비한다.
		persistRental(lent, other, RentalStatus.ACCEPTED);
		persistRental(lent, other, RentalStatus.HANDED_OVER);
		persistRental(borrowed, member, RentalStatus.RECEIVED);
		persistRental(borrowed, member, RentalStatus.RETURNED);
		persistRental(borrowed, member, RentalStatus.COMPLETED);
		persistRental(deleted, other, RentalStatus.COMPLETED);
		deleted.delete(NOW);

		// 대상 회원의 집계 제외 상태와 다른 회원끼리의 진행 중·완료 거래도 함께 둔다.
		for (RentalStatus status : List.of(RentalStatus.REQUESTED, RentalStatus.REJECTED, RentalStatus.EXPIRED,
				RentalStatus.INVALIDATED, RentalStatus.CANCELED)) {
			persistRental(lent, other, status);
		}
		persistRental(borrowed, unrelated, RentalStatus.ACCEPTED);
		persistRental(borrowed, unrelated, RentalStatus.COMPLETED);
		flushAndClear();

		MyProfileResponse profile = service.getMyProfile(member.getId());
		assertThat(profile.inProgressRentalCount()).isEqualTo(4);
		assertThat(profile.completedRentalCount()).isEqualTo(2);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = "   ")
	@DisplayName("사진 키에 내용이 없으면 URL은 null이고 옷과 거래가 없으면 모든 개수는 0이다")
	void returnsTheStoredProfileWithoutAnImageOrActivity(String imageKey) {
		// 하이픈이 든 기존 전화번호와 내용이 없는 사진 키를 저장한다.
		User member = em.persist(User.builder().kakaoId("profile-no-activity").nickname("내프로필")
				.phone(PHONE).profileImageKey(imageKey).build());
		flushAndClear();

		MyProfileResponse profile = service.getMyProfile(member.getId());
		assertThat(profile.userId()).isEqualTo(member.getId());
		assertThat(profile.nickname()).isEqualTo("내프로필");
		assertThat(profile.region()).isEqualTo(new RegionResponse(14, "서울", "마포구"));
		assertThat(profile.phone()).isEqualTo(PHONE);
		assertThat(profile.profileImageUrl()).isNull();
		assertThat(profile.clothesCount()).isZero();
		assertThat(profile.inProgressRentalCount()).isZero();
		assertThat(profile.completedRentalCount()).isZero();
	}

	@Test
	@DisplayName("사진 키에 내용이 있으면 저장소에서 만든 URL을 반환한다")
	void returnsAStorageUrlForTheProfileImage() {
		User member = em.persist(User.builder().kakaoId("profile-image").nickname("사진회원")
				.phone(PHONE).profileImageKey("profiles/avatar.jpg").build());
		flushAndClear();

		assertThat(service.getMyProfile(member.getId()).profileImageUrl()).isEqualTo("/local-images/profiles/avatar.jpg");
	}

	@Test
	@DisplayName("공개 프로필은 세 쿼리로 회원과 활동 요약을 조회하고 활동이 없으면 0을 반환한다")
	void returnsThePublicProfileWithoutActivityInThreeQueries() {
		// 가입 시각을 고정해 조회 결과가 DB 생성 시각을 그대로 사용하는지 확인한다.
		User member = em.persist(User.builder().kakaoId("public-profile").nickname("공개회원")
				.phone(PHONE).profileImageKey("profiles/public.jpg").build());
		LocalDateTime createdAt = LocalDateTime.of(2026, 10, 8, 14, 30, 0, 123_456_000);
		em.flush();
		jdbc.update("update users set created_at = ? where id = ?", createdAt, member.getId());
		em.clear();

		// 영속성 컨텍스트를 비운 뒤 공개 프로필 조회에서 실행된 SQL만 센다.
		Statistics statistics = em.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		long before = statistics.getPrepareStatementCount();

		UserProfileResponse profile = service.getUserProfile(member.getId());

		assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(3);
		assertThat(profile).isEqualTo(new UserProfileResponse(member.getId(), "공개회원", "/local-images/profiles/public.jpg",
				new RegionResponse(14, "서울", "마포구"), createdAt, 0, 0, 0));
	}

	@Test
	@DisplayName("공개 프로필은 요청자가 아닌 조회 대상 회원의 옷과 빌린·빌려준 거래를 집계한다")
	void countsActivityForThePublicProfileTarget() {
		// 요청자의 활동도 준비해 조회 대상의 집계와 구분한다.
		User requester = persistUser("public-profile-viewer", "조회요청자");
		User target = persistUser("public-profile-target", "공개대상회원");
		User other = persistUser("public-profile-other", "거래상대회원");
		Clothing requesterClothes = persistClothing(requester, "요청자가 빌려준 옷");
		persistClothing(requester, "요청자의 다른 옷");
		persistRental(requesterClothes, other, RentalStatus.HANDED_OVER);

		// 삭제한 옷은 옷 개수에서 제외하고 양쪽 역할의 진행 중·완료 거래는 각각 센다.
		Clothing lent = persistClothing(target, "대상이 빌려준 옷");
		Clothing deleted = persistClothing(target, "대상이 거래 후 삭제한 옷");
		Clothing borrowed = persistClothing(other, "대상이 빌린 옷");
		persistRental(lent, other, RentalStatus.ACCEPTED);
		persistRental(borrowed, target, RentalStatus.RECEIVED);
		persistRental(borrowed, target, RentalStatus.RETURNED);
		persistRental(deleted, other, RentalStatus.COMPLETED);
		persistRental(borrowed, target, RentalStatus.COMPLETED);
		persistRental(lent, other, RentalStatus.REQUESTED);
		deleted.delete(NOW);
		flushAndClear();

		UserProfileResponse profile = service.getUserProfile(target.getId());
		assertThat(profile.userId()).isEqualTo(target.getId());
		assertThat(profile.clothesCount()).isEqualTo(1);
		assertThat(profile.inProgressRentalCount()).isEqualTo(3);
		assertThat(profile.completedRentalCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("없거나 정지·탈퇴·프로필 미완성인 회원은 내 프로필과 공개 프로필에서 모두 같은 오류를 반환한다")
	void hidesMembersThatAreNotActiveAndComplete() {
		// 프로필을 완성한 뒤 정지되거나 탈퇴한 회원을 준비한다.
		User suspended = persistUser("profile-suspended", "정지회원");
		User deleted = persistUser("profile-deleted", "탈퇴회원");
		// 닉네임과 전화번호 중 하나라도 없거나 공백이면 프로필을 공개하지 않는다.
		User missingNickname = em.persist(User.builder().kakaoId("profile-missing-nickname").phone(PHONE).build());
		User blankNickname = persistUser("profile-blank-nickname", "   ");
		User missingPhone = em.persist(User.builder().kakaoId("profile-missing-phone").nickname("전화번호없음").build());
		User blankPhone = em.persist(User.builder().kakaoId("profile-blank-phone").nickname("전화번호공백")
				.phone("   ").build());
		em.flush();
		jdbc.update("update users set status = 'SUSPENDED' where id = ?", suspended.getId());
		DeletedUserFixture.markDeleted(jdbc, deleted.getId());
		em.clear();

		for (Long userId : List.of(Long.MAX_VALUE, suspended.getId(), deleted.getId(), missingNickname.getId(),
				blankNickname.getId(), missingPhone.getId(), blankPhone.getId())) {
			assertThatExceptionOfType(BaseException.class).isThrownBy(() -> service.getMyProfile(userId))
					.satisfies(exception -> assertThat(exception.getResponseCode()).isEqualTo(UserErrorCode.USER_NOT_FOUND));
			assertThatExceptionOfType(BaseException.class).isThrownBy(() -> service.getUserProfile(userId))
					.satisfies(exception -> assertThat(exception.getResponseCode()).isEqualTo(UserErrorCode.USER_NOT_FOUND));
		}
	}

	private User persistUser(String kakaoId, String nickname) {
		return em.persist(User.builder().kakaoId(kakaoId).nickname(nickname).phone(PHONE).build());
	}

	private Clothing persistClothing(User owner, String title) {
		return em.persist(Clothing.builder().owner(owner).region(em.find(Region.class, 14)).title(title)
				.category(ClothingCategory.TOP).size(ClothingSize.M).totalLength(new BigDecimal("60.0"))
				.rentalFee(10000).deliveryAvailable(false)
				.laundryBy(LaundryBy.OWNER).laundryMethod(LaundryMethod.DRY_CLEAN).build());
	}

	private void persistRental(Clothing clothing, User borrower, RentalStatus status) {
		// 집계할 상태를 준비하기 위해 대여 신청을 저장한 뒤 DB에서 상태를 설정한다.
		LocalDate startDate = NOW.toLocalDate().plusDays(5);
		Rental rental = em.persistAndFlush(Rental.request(clothing, borrower,
				new RentalPeriod(startDate, startDate.plusDays(1)), TradeMethod.DIRECT, NOW));
		jdbc.update("update rentals set status = ? where id = ?", status.name(), rental.getId());
	}

	private void flushAndClear() {
		em.flush();
		em.clear();
	}

}
