package com.keepit.user.service;

import static com.keepit.image.FileDeletionTestSupport.awaitFileDeletions;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.clothing.dto.ClothingCreateRequest;
import com.keepit.clothing.dto.ClothingPhotoRequest;
import com.keepit.clothing.dto.MeasurementRequest;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.service.ClothingService;
import com.keepit.global.exception.BaseException;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.global.s3.FileUploader;
import com.keepit.image.service.ImageService;
import com.keepit.region.entity.Region;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.service.RentalService;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.entity.User;
import com.keepit.user.repository.RefreshTokenRepository;
import com.keepit.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

/** 테스트 전체를 트랜잭션으로 묶지 않고 실제 MySQL 커밋과 행 잠금으로 요청 순서를 제어한다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class UserDeleteConcurrencyTest {

	private static final String SUCCESS = "SUCCESS";
	private static final int TIMEOUT = 30;
	private static final UserDeleteRequest NO_REASON = new UserDeleteRequest(null, null);

	@Autowired private UserDeleteService userDeleteService;
	@Autowired @Qualifier("fileDeletionExecutor") private Executor fileDeletionExecutor;
	@Autowired private RentalService rentalService;
	@Autowired private ClothingService clothingService;
	@Autowired private ImageService imageService;
	@Autowired private KakaoMemberService members;
	@Autowired private UserRepository users;
	@Autowired private RefreshTokenRepository tokens;
	@Autowired private PlatformTransactionManager transactions;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private EntityManager em;
	@Autowired private Clock clock;
	@MockitoSpyBean private ClothingRepository clothingRepository;
	@MockitoBean private KakaoOAuthClient kakao;
	@MockitoBean private FileUploader uploader;

	private final ExecutorService workers = Executors.newFixedThreadPool(3);
	private final List<Long> memberIds = new ArrayList<>();
	private final Set<String> uploaded = ConcurrentHashMap.newKeySet();
	private final Set<String> remainingFiles = ConcurrentHashMap.newKeySet();
	private TransactionTemplate tx;
	private Member owner;
	private Member borrower;

	private record Member(Long id, long kakaoId, Long sessionId) {
	}

	@BeforeEach
	void setUp() {
		// 작업 스레드가 시작하기 전에 회원과 세션을 커밋한다.
		tx = new TransactionTemplate(transactions);
		tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		owner = member(83070001L, "경합옷주인");
		borrower = member(83070002L, "경합대여자");
		when(kakao.unlink(anyLong())).thenReturn(KakaoUnlinkResult.UNLINKED);

		// 파일 저장소만 대체하고 업로드·이미지 연결·커밋 후 삭제는 실제 서비스를 거친다.
		when(uploader.upload(any(), eq("clothes"))).thenAnswer(invocation -> {
			String key = "clothes/" + UUID.randomUUID() + ".jpg";
			uploaded.add(key);
			remainingFiles.add(key);
			return key;
		});
		when(uploader.getUrl(anyString())).thenAnswer(invocation -> "/local-images/" + invocation.getArgument(0));
		doAnswer(invocation -> {
			remainingFiles.remove(invocation.getArgument(0, String.class));
			return null;
		}).when(uploader).delete(anyString());
	}

	@AfterEach
	void verifyAndCleanUp() throws InterruptedException {
		// 진행 중인 요청과 정리 SQL이 경합하지 않도록 작업 종료를 먼저 확인한다.
		workers.shutdown();
		if (!workers.awaitTermination(TIMEOUT, SECONDS)) {
			workers.shutdownNow();
			assertThat(workers.awaitTermination(TIMEOUT, SECONDS)).isTrue();
		}
		try {
			// 요청 스레드가 제출한 삭제까지 마친 뒤 테스트 데이터와 저장소 모의를 정리한다.
			awaitFileDeletions(fileDeletionExecutor);

			// 모든 경합에서 탈퇴한 회원이 참여한 진행 중 거래는 없어야 한다.
			tx.executeWithoutResult(status -> {
				for (Long id : memberIds) {
					assertThat(jdbc.queryForObject("""
							SELECT COUNT(*) FROM rentals r JOIN users u ON u.id = ?
							WHERE u.status = 'DELETED' AND (r.owner_id = u.id OR r.borrower_id = u.id)
							  AND r.status IN ('ACCEPTED', 'HANDED_OVER', 'RECEIVED', 'RETURNED')
							""", Long.class, id)).isZero();
				}
			});
		} finally {
			tx.executeWithoutResult(status -> removeFixtures());
		}
	}

	private void removeFixtures() {
		// 이 테스트가 만든 회원이 소유한 행과 직접 발급받은 파일 키만 FK 순서에 맞춰 지운다.
		for (String key : uploaded) {
			jdbc.update("DELETE FROM file_deletion_tasks WHERE image_key = ?", key);
		}
		for (Long id : memberIds) {
			// 해당 회원의 발송 작업과 기기를 먼저 지우고 대여를 참조하는 알림도 정리한다.
			jdbc.update("DELETE FROM push_delivery_tasks WHERE push_device_id IN (SELECT id FROM push_devices WHERE user_id = ?)",
					id);
			jdbc.update("DELETE FROM push_devices WHERE user_id = ?", id);
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", id);
		}
		for (Long id : memberIds) {
			jdbc.update("DELETE FROM rental_status_logs WHERE rental_id IN (SELECT id FROM rentals WHERE owner_id = ?)", id);
			jdbc.update("DELETE FROM rentals WHERE owner_id = ?", id);
			jdbc.update("DELETE FROM clothing_photos WHERE clothing_id IN (SELECT id FROM clothes WHERE owner_id = ?)", id);
			jdbc.update("DELETE FROM clothing_colors WHERE clothing_id IN (SELECT id FROM clothes WHERE owner_id = ?)", id);
			jdbc.update("DELETE FROM clothing_unavailable_periods WHERE clothing_id IN (SELECT id FROM clothes WHERE owner_id = ?)", id);
			jdbc.update("DELETE FROM clothes WHERE owner_id = ?", id);
			jdbc.update("DELETE FROM images WHERE uploader_id = ?", id);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", id);
		}
		for (Long id : memberIds) {
			jdbc.update("DELETE FROM users WHERE id = ?", id);
		}
	}

	@ParameterizedTest(name = "주인 탈퇴 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("수락이 먼저 옷을 잠그면 탈퇴는 수락 커밋을 보고 USER_409_1로 거절한다")
	void acceptanceCommitsFirst(boolean ownerLeaves) throws Exception {
		// 수락이 먼저 커밋되면 대기하던 탈퇴 요청이 진행 중 거래를 확인하고 중단해야 한다.
		Long rentalId = request(borrower, clothing(owner));
		Member departing = ownerLeaves ? owner : borrower;
		String result = deleteBehindWrite(departing, "clothes", () -> rentalService.accept(owner.id(), rentalId));

		assertThat(result).isEqualTo("USER_409_1");
		verifyNoInteractions(kakao);
		tx.executeWithoutResult(status -> {
			assertMember(departing, "ACTIVE");
			assertRental(rentalId, "ACCEPTED");
			// 탈퇴가 거절됐으므로 최초 신청과 수락 알림만 남아야 한다.
			assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"), tuple(borrower.id(), "ACCEPTED"));
		});
	}

	@ParameterizedTest(name = "주인 탈퇴 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("탈퇴가 카카오 응답을 기다리는 동안 수락은 옷 잠금에서 대기하고 탈퇴 커밋 후 거절된다")
	void deletionCommitsBeforeAcceptance(boolean ownerLeaves) throws Exception {
		Long rentalId = request(borrower, clothing(owner));
		Member departing = ownerLeaves ? owner : borrower;
		String result = duringUnlink(departing, false, "clothes", () -> rentalService.accept(owner.id(), rentalId));

		// 먼저 끝난 신청의 상태 오류 또는 탈퇴한 참여자 오류만 정상 거절이다.
		assertThat(result).isIn("RENTAL_409_4", "RENTAL_409_8");
		tx.executeWithoutResult(status -> {
			assertMember(departing, "DELETED");
			assertRental(rentalId, ownerLeaves ? "INVALIDATED" : "CANCELED");
			// 탈퇴가 먼저 커밋된 경우 남은 상대방만 해당 종료 알림을 받는다.
			if (ownerLeaves) {
				assertRentalNotifications(rentalId, tuple(borrower.id(), "INVALIDATED"));
			} else {
				assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"), tuple(owner.id(), "CANCELED"));
			}
		});
	}

	@ParameterizedTest(name = "주인 탈퇴 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("카카오 연결 해제 실패로 탈퇴가 롤백되면 기다리던 수락이 성공한다")
	void failedUnlinkReleasesAcceptance(boolean ownerLeaves) throws Exception {
		// 카카오 연결 해제 실패로 탈퇴가 롤백되면 대기 중이던 수락이 가능해야 한다.
		Long rentalId = request(borrower, clothing(owner));
		Member departing = ownerLeaves ? owner : borrower;
		String result = duringUnlink(departing, true, "clothes", () -> rentalService.accept(owner.id(), rentalId));

		assertThat(result).isEqualTo(SUCCESS);
		tx.executeWithoutResult(status -> {
			assertMember(departing, "ACTIVE");
			assertRental(rentalId, "ACCEPTED");
			// 실패한 탈퇴가 만들었던 종료 알림은 롤백되고 이후 수락 알림은 커밋된다.
			assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"), tuple(borrower.id(), "ACCEPTED"));
		});
	}

	@ParameterizedTest(name = "취소 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("취소·거절이 먼저 커밋되면 탈퇴가 같은 신청을 다시 종료하지 않는다")
	void pendingRequestClosedBeforeDeletion(boolean cancel) throws Exception {
		// 취소나 거절이 먼저 끝나면 뒤따른 탈퇴가 신청 상태를 덮어쓰지 않아야 한다.
		Long rentalId = request(borrower, clothing(owner));
		Member departing = cancel ? owner : borrower;
		String result = deleteBehindWrite(departing, "clothes", () -> closeRequest(rentalId, cancel));

		assertThat(result).isEqualTo(SUCCESS);
		tx.executeWithoutResult(status -> {
			assertMember(departing, "DELETED");
			assertRental(rentalId, cancel ? "CANCELED" : "REJECTED");
			// 먼저 받은 취소 또는 거절 알림은 그 수신자가 탈퇴할 때만 함께 지워진다.
			if (cancel) {
				assertRentalNotifications(rentalId);
			} else {
				assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"));
			}
		});
	}

	@ParameterizedTest(name = "취소 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("탈퇴가 먼저 신청을 종료하면 뒤늦은 취소·거절은 이력을 추가하지 않는다")
	void pendingRequestClosedByDeletion(boolean cancel) throws Exception {
		// 탈퇴로 신청이 이미 종료되면 뒤늦은 취소나 거절은 상태 오류로 끝나야 한다.
		Long rentalId = request(borrower, clothing(owner));
		Member departing = cancel ? owner : borrower;
		String result = duringUnlink(departing, false, "clothes", () -> closeRequest(rentalId, cancel));

		assertThat(result).isEqualTo("RENTAL_409_4");
		tx.executeWithoutResult(status -> {
			assertMember(departing, "DELETED");
			assertRental(rentalId, cancel ? "INVALIDATED" : "CANCELED");
			// 뒤늦은 취소·거절로 상대방에게 알림이 중복 생성되지 않아야 한다.
			if (cancel) {
				assertRentalNotifications(rentalId, tuple(borrower.id(), "INVALIDATED"));
			} else {
				assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"), tuple(owner.id(), "CANCELED"));
			}
		});
	}

	@ParameterizedTest(name = "주인 잠금 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("수락은 캐시된 회원이 있어도 주인과 대여자 양쪽의 상태를 ID 순 잠금 조회로 다시 읽는다")
	void acceptanceWaitsForEitherParticipant(boolean lockOwner) throws Exception {
		// 대여자의 ID가 더 작도록 역할을 뒤집어 주인부터 잠그는 구현을 구분한다.
		Long rentalId = request(owner, clothing(borrower));
		Member held = lockOwner ? borrower : owner;
		Future<String> acceptance = tx.execute(status -> {
			users.lockById(held.id()).orElseThrow();
			Future<String> future = workers.submit(() -> outcome(() -> tx.executeWithoutResult(ignored -> {
				em.find(User.class, held.id());
				rentalService.accept(borrower.id(), rentalId);
			})));

			// INSERT의 외래 키 확인에서 기다리는 것과 두 참여자 상태의 잠금 조회를 구분한다.
			String sql = awaitLock(future, "users");
			assertThat(sql).contains("status", "order by").doesNotContain("nickname", "kakao_id");
			return future;
		});
		assertThat(acceptance.get(TIMEOUT, SECONDS)).isEqualTo(SUCCESS);
		tx.executeWithoutResult(status -> assertRental(rentalId, "ACCEPTED"));
	}

	@Test
	@DisplayName("대여 신청이 먼저 커밋되면 탈퇴가 새 신청의 옷을 잠그는 시도부터 다시 시작한다")
	void requestAddedAfterFirstLookup() throws Exception {
		Long clothingId = clothing(owner);
		String result = deleteBehindWrite(borrower, "users", () -> request(borrower, clothingId));

		// 첫 조회에는 신청이 없었다. 두 번째 시도에서만 신청한 옷이 잠금 대상이 된다.
		assertThat(result).isEqualTo(SUCCESS);
		verify(clothingRepository).lockIdsInOrder(List.of(clothingId));
		verify(kakao).unlink(borrower.kakaoId());
		tx.executeWithoutResult(status -> {
			assertMember(borrower, "DELETED");
			Long rentalId = jdbc.queryForObject("SELECT id FROM rentals WHERE clothing_id = ?", Long.class, clothingId);
			assertRental(rentalId, "CANCELED");
			// 새 신청과 탈퇴에 따른 취소가 모두 같은 옷 주인의 알림함에 남는다.
			assertRentalNotifications(rentalId, tuple(owner.id(), "REQUEST_ARRIVED"), tuple(owner.id(), "CANCELED"));
		});
	}

	@Test
	@DisplayName("신청자 탈퇴 중 도착한 신규 신청은 회원 잠금에서 기다리고 커밋 뒤 거절된다")
	void deletedBorrowerCannotLeaveANewRequest() throws Exception {
		// 탈퇴가 회원 잠금을 먼저 얻으면 대기하던 신청이 탈퇴 후 저장되지 않아야 한다.
		Long clothingId = clothing(owner);
		String result = duringUnlink(borrower, false, "users", () -> request(borrower, clothingId));

		assertThat(result).isEqualTo("RENTAL_409_8");
		tx.executeWithoutResult(status -> {
			assertMember(borrower, "DELETED");
			assertThat(jdbc.queryForList("SELECT id FROM rentals WHERE borrower_id = ?", borrower.id())).isEmpty();
		});
	}

	@ParameterizedTest(name = "기존 이력 = {0}")
	@ValueSource(booleans = {false, true})
	@DisplayName("주인 탈퇴 뒤에는 물리 삭제한 옷과 숨긴 옷 모두 신규 신청을 받지 않는다")
	void deletedOwnerCannotReceiveNewRequest(boolean hasHistory) throws Exception {
		// 옷의 거래 이력 유무에 따라 탈퇴 후 숨긴 옷과 삭제한 옷의 신청 오류를 구분한다.
		Long clothingId = clothing(owner);
		if (hasHistory) {
			rentalService.cancel(borrower.id(), request(borrower, clothingId), null);
		}
		String result = duringUnlink(owner, false, "clothes", () -> request(borrower, clothingId));

		assertThat(result).isEqualTo(hasHistory ? "RENTAL_409_3" : "RENTAL_404_2");
		tx.executeWithoutResult(status -> {
			assertMember(owner, "DELETED");
			assertThat(jdbc.queryForList("SELECT status FROM rentals WHERE clothing_id = ?", String.class, clothingId))
					.isEqualTo(hasHistory ? List.of("CANCELED") : List.of());
		});
	}

	@Test
	@DisplayName("옷 등록이 먼저 커밋되면 탈퇴가 새 옷까지 잠그고 등록 사진과 함께 정리한다")
	void clothingAddedAfterFirstLookup() throws Exception {
		// 첫 조회에서 빠진 옷이 등록되면 탈퇴를 다시 시도해 새 옷까지 잠그고 정리해야 한다.
		ClothingCreateRequest request = registration();
		List<Long> created = new ArrayList<>();
		String result = deleteBehindWrite(owner, "users", () -> created.add(clothingService.register(owner.id(), request)));

		assertThat(result).isEqualTo(SUCCESS);
		assertThat(created).hasSize(1);
		verify(clothingRepository).lockIdsInOrder(created);
		verify(kakao).unlink(owner.kakaoId());
		assertNoClothingOrImages();
	}

	@Test
	@DisplayName("이미지 업로드가 먼저 커밋되면 탈퇴가 새 미연결 이미지와 파일을 정리한다")
	void uploadCommitsFirst() throws Exception {
		// 업로드가 먼저 커밋되면 회원 잠금을 얻은 탈퇴 요청이 새 이미지까지 정리해야 한다.
		assertThat(deleteBehindWrite(owner, "users", this::upload)).isEqualTo(SUCCESS);
		assertThat(uploaded).hasSize(1);
		assertNoClothingOrImages();
	}

	@ParameterizedTest(name = "옷 등록 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("탈퇴가 먼저 회원을 잠그면 뒤늦은 옷 등록·이미지 업로드는 커밋 뒤 거절된다")
	void deletionPreventsNewClothingAndUploads(boolean register) throws Exception {
		// 옷 등록에 필요한 세 사진은 탈퇴 시작 전에 미리 커밋한다.
		Runnable operation = writeOperation(register);
		String result = duringUnlink(owner, false, "users", operation);

		assertThat(result).isEqualTo("GLOBAL_401");
		assertNoClothingOrImages();
	}

	@ParameterizedTest(name = "옷 등록 = {0}")
	@ValueSource(booleans = {true, false})
	@DisplayName("필터 통과 후 정지된 회원도 옷 등록과 이미지 업로드를 할 수 없다")
	void suspendedMemberCannotWrite(boolean register) {
		Runnable operation = writeOperation(register);
		jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", owner.id());
		assertThat(outcome(operation)).isEqualTo("AUTH_403_1");

		// 등록 전의 미연결 사진은 유지하되 새 이미지나 연결은 없어야 한다.
		tx.executeWithoutResult(status -> {
			assertThat(jdbc.queryForList("SELECT id FROM clothes WHERE owner_id = ?", owner.id())).isEmpty();
			assertThat(jdbc.queryForList("SELECT linked_at FROM images WHERE uploader_id = ?", owner.id()))
					.hasSize(register ? 3 : 0).allSatisfy(row -> assertThat(row.get("linked_at")).isNull());
		});
	}

	@Test
	@DisplayName("서로의 옷을 신청한 두 회원이 동시에 탈퇴해도 같은 순서로 옷을 잠그고 이력을 한 번씩 남긴다")
	void mutualRequestsAndSimultaneousDeletions() throws Exception {
		// 서로 신청한 두 회원이 동시에 탈퇴해도 각 신청이 한 번씩만 종료되는지 확인한다.
		Long first = request(borrower, clothing(owner));
		Long second = request(owner, clothing(borrower));
		List<String> results = race(() -> delete(owner), () -> delete(borrower));

		assertThat(results).containsExactly(SUCCESS, SUCCESS);
		tx.executeWithoutResult(status -> {
			assertMember(owner, "DELETED");
			assertMember(borrower, "DELETED");
			String firstStatus = rentalStatus(first);
			assertThat(firstStatus).isIn("CANCELED", "INVALIDATED");
			assertRental(first, firstStatus);
			assertRental(second, firstStatus.equals("CANCELED") ? "INVALIDATED" : "CANCELED");
		});
	}

	@Test
	@DisplayName("두 옷의 주인과 대여자가 서로 반대일 때 동시 수락 두 건과 탈퇴가 교착 없이 끝난다")
	void concurrentAcceptancesAndDeletionAcrossClothes() throws Exception {
		Long first = request(borrower, clothing(owner));
		Long second = request(owner, clothing(borrower));
		List<String> results = race(() -> delete(owner), () -> rentalService.accept(owner.id(), first),
				() -> rentalService.accept(borrower.id(), second));

		// 탈퇴가 먼저면 두 신청이 종료되고, 어느 한쪽이라도 수락이 먼저면 탈퇴만 거절된다.
		tx.executeWithoutResult(status -> {
			if (results.get(0).equals(SUCCESS)) {
				assertThat(results.subList(1, 3)).allSatisfy(result -> assertThat(result).isIn("RENTAL_409_4", "RENTAL_409_8"));
				assertMember(owner, "DELETED");
				assertRental(first, "INVALIDATED");
				assertRental(second, "CANCELED");
			} else {
				assertThat(results).containsExactly("USER_409_1", SUCCESS, SUCCESS);
				assertMember(owner, "ACTIVE");
				assertRental(first, "ACCEPTED");
				assertRental(second, "ACCEPTED");
			}
		});
	}

	private String deleteBehindWrite(Member departing, String table, Runnable write) throws Exception {
		// 첫 서비스 호출을 바깥 트랜잭션에 참여시켜 커밋 직전까지 행 잠금을 유지한다.
		Future<String> deletion = tx.execute(status -> {
			write.run();
			em.flush();
			Future<String> future = workers.submit(() -> outcome(() -> delete(departing)));
			awaitLock(future, table);
			return future;
		});
		return deletion.get(TIMEOUT, SECONDS);
	}

	private String duringUnlink(Member departing, boolean fail, String table, Runnable operation) throws Exception {
		// 탈퇴의 마지막 외부 호출에서 대기해 DB 정리는 끝났지만 커밋하지 않은 시점을 고정한다.
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		when(kakao.unlink(departing.kakaoId())).thenAnswer(invocation -> {
			entered.countDown();
			assertThat(release.await(TIMEOUT, SECONDS)).as("카카오 응답 허용").isTrue();
			if (fail) {
				throw new RestClientException("연결 해제 실패");
			}
			return KakaoUnlinkResult.UNLINKED;
		});

		Future<String> deletion = workers.submit(() -> outcome(() -> delete(departing)));
		Future<String> waiting;
		try {
			assertThat(entered.await(TIMEOUT, SECONDS)).as("카카오 호출 진입").isTrue();
			waiting = workers.submit(() -> outcome(operation));
			awaitLock(waiting, table);
		} finally {
			// 검증이 실패해도 카카오 대기를 풀어 다음 테스트에 잠금이 남지 않게 한다.
			release.countDown();
		}
		assertThat(deletion.get(TIMEOUT, SECONDS)).isEqualTo(fail ? "USER_502_1" : SUCCESS);
		verify(kakao).unlink(departing.kakaoId());
		return waiting.get(TIMEOUT, SECONDS);
	}

	private String awaitLock(Future<String> waiting, String table) {
		// FK 확인 중 막힌 INSERT나 이미지 연결 UPDATE는 회원 잠금 조회로 인정하지 않는다.
		String sql = await().alias(table + " 행 SELECT FOR UPDATE 대기").atMost(10, SECONDS)
				.until(() -> {
					assertThat(waiting.isDone()).as("잠금 해제 전 요청이 끝나면 안 된다").isFalse();
					List<String> queries = jdbc.queryForList("""
							SELECT LOWER(info) FROM information_schema.processlist
							WHERE id <> CONNECTION_ID() AND db = DATABASE() AND command IN ('Query', 'Execute')
							  AND REGEXP_REPLACE(LOWER(info), '[[:space:]]+', ' ') LIKE ?
							""", String.class, "select%from " + table + " %for update%");
					return queries.isEmpty() ? "" : queries.get(0);
				}, query -> !query.isEmpty());
		assertThat(waiting.isDone()).isFalse();
		return sql;
	}

	private List<String> race(Runnable... operations) throws Exception {
		// 각 스레드가 준비된 후 한 번에 출발시키고 결과는 요청 순서대로 받는다.
		CountDownLatch ready = new CountDownLatch(operations.length);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<String>> futures = new ArrayList<>();
		for (Runnable operation : operations) {
			futures.add(workers.submit(() -> {
				ready.countDown();
				assertThat(start.await(TIMEOUT, SECONDS)).isTrue();
				return outcome(operation);
			}));
		}
		try {
			assertThat(ready.await(TIMEOUT, SECONDS)).isTrue();
		} finally {
			start.countDown();
		}
		List<String> results = new ArrayList<>();
		for (Future<String> future : futures) {
			results.add(future.get(TIMEOUT, SECONDS));
		}
		return results;
	}

	private String outcome(Runnable operation) {
		// 업무 오류만 코드로 비교한다. 데드락·잠금 시간 초과 등은 그대로 테스트 실패로 전파한다.
		try {
			operation.run();
			return SUCCESS;
		} catch (BaseException exception) {
			return exception.getResponseCode().getCode();
		}
	}

	private void assertMember(Member member, String expected) {
		// 탈퇴 상태, 세션, 기기가 커밋 또는 롤백 결과에 맞게 남는지 확인한다.
		assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, member.id())).isEqualTo(expected);
		List<Long> sessions = jdbc.queryForList("SELECT id FROM refresh_tokens WHERE user_id = ?", Long.class, member.id());
		List<String> devices = jdbc.queryForList("SELECT token FROM push_devices WHERE user_id = ?", String.class, member.id());
		if (expected.equals("DELETED")) {
			assertThat(sessions).isEmpty();
			assertThat(devices).isEmpty();
		} else {
			assertThat(sessions).containsExactly(member.sessionId());
			assertThat(devices).containsExactly(deviceToken(member.id()));
		}
	}

	private String rentalStatus(Long rentalId) {
		return jdbc.queryForObject("SELECT status FROM rentals WHERE id = ?", String.class, rentalId);
	}

	private void assertRental(Long rentalId, String expected) {
		// 롤백된 전이나 중복 처리가 이력에 남지 않아야 한다.
		assertThat(rentalStatus(rentalId)).isEqualTo(expected);
		assertThat(jdbc.queryForList("SELECT to_status FROM rental_status_logs WHERE rental_id = ? ORDER BY id",
				String.class, rentalId)).containsExactly("REQUESTED", expected);
	}

	private void assertRentalNotifications(Long rentalId, Tuple... expected) {
		// 같은 대여의 알림을 수신자와 타입별로 비교해 중복과 잘못된 대상도 잡는다.
		assertThat(jdbc.query("""
				SELECT user_id, type FROM notifications WHERE rental_id = ?
				""", (row, index) -> tuple(row.getLong("user_id"), row.getString("type")), rentalId))
				.containsExactlyInAnyOrder(expected);
	}

	private void assertNoClothingOrImages() {
		tx.executeWithoutResult(status -> {
			assertMember(owner, "DELETED");
			assertThat(jdbc.queryForList("SELECT id FROM clothes WHERE owner_id = ?", owner.id())).isEmpty();
			assertThat(jdbc.queryForList("SELECT id FROM images WHERE uploader_id = ?", owner.id())).isEmpty();
		});
		// 탈퇴가 커밋된 뒤 별도 스레드에서 파일과 작업 행까지 지워야 한다.
		awaitFileDeletions(fileDeletionExecutor);
		assertThat(remainingFiles).isEmpty();
		for (String key : uploaded) {
			assertThat(jdbc.queryForList("SELECT id FROM file_deletion_tasks WHERE image_key = ?", key)).isEmpty();
		}
	}

	private Member member(long kakaoId, String nickname) {
		User user = users.saveAndFlush(User.builder().kakaoId(Long.toString(kakaoId))
				.nickname(nickname).phone("01012345678").build());
		memberIds.add(user.getId());
		members.login(user.getKakaoId());

		// 경합 결과에 따라 등록 기기가 삭제되거나 보존되는지 볼 수 있게 회원마다 한 건을 준비한다.
		jdbc.update("""
				INSERT INTO push_devices (user_id, token, last_registered_at, created_at, updated_at)
				VALUES (?, ?, NOW(6), NOW(6), NOW(6))
				""", user.getId(), deviceToken(user.getId()));
		return new Member(user.getId(), kakaoId, tokens.findByUserId(user.getId()).orElseThrow().getId());
	}

	private String deviceToken(Long memberId) {
		return "delete-race-device-" + memberId;
	}

	private Long clothing(Member lender) {
		return tx.execute(status -> {
			Clothing clothing = Clothing.builder().owner(em.getReference(User.class, lender.id()))
					.region(em.find(Region.class, 14)).title("경합 셔츠").category(ClothingCategory.TOP)
					.size(ClothingSize.M).totalLength(new BigDecimal("60.0")).rentalFee(10000)
					.laundryBy(LaundryBy.BORROWER).laundryMethod(LaundryMethod.DRY_CLEAN).build();
			em.persist(clothing);
			return clothing.getId();
		});
	}

	private Long request(Member applicant, Long clothingId) {
		LocalDate start = LocalDate.now(clock).plusDays(10);
		return rentalService.request(applicant.id(), clothingId, new RentalPeriod(start, start.plusDays(2)),
				TradeMethod.DIRECT, true);
	}

	private void delete(Member member) {
		userDeleteService.deleteUser(member.id(), member.sessionId(), NO_REASON);
	}

	private void closeRequest(Long rentalId, boolean cancel) {
		if (cancel) {
			rentalService.cancel(borrower.id(), rentalId, null);
		} else {
			rentalService.reject(owner.id(), rentalId, RejectReason.OWNER_USE, null);
		}
	}

	private Runnable writeOperation(boolean register) {
		if (register) {
			ClothingCreateRequest request = registration();
			return () -> clothingService.register(owner.id(), request);
		}
		return this::upload;
	}

	private Long upload() {
		byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 0x4A, 0x46, 0x49};
		return imageService.upload(owner.id(), new MockMultipartFile("file", "photo.jpg", "image/jpeg", jpeg), null).imageId();
	}

	private ClothingCreateRequest registration() {
		// 정상 등록에 필요한 필수 사진 세 장과 상의 실측을 준비해 회원 상태만 변수로 둔다.
		List<ClothingPhotoRequest> photos = List.of(new ClothingPhotoRequest(upload(), PhotoPart.FRONT, 0, null),
				new ClothingPhotoRequest(upload(), PhotoPart.BACK, 1, null),
				new ClothingPhotoRequest(upload(), PhotoPart.LABEL, 2, null));
		MeasurementRequest measurement = new MeasurementRequest(new BigDecimal("60.0"), null, null, null,
				null, null, null, null);
		return new ClothingCreateRequest("경합 셔츠", "테스트 셔츠", ClothingCategory.TOP, ClothingSize.M,
				List.of(Color.NAVY), measurement, false, null, 14, 15000, false, null,
				LaundryBy.BORROWER, LaundryMethod.DRY_CLEAN, List.of(), photos);
	}
}
