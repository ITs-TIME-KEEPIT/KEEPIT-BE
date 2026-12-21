package com.keepit.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserRole;
import com.keepit.user.repository.UserRepository;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/** 요청마다 실제로 커밋하거나 롤백하도록 테스트 자체에는 트랜잭션을 두지 않는다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class UserDeleteIntegrationTest {

	private static final String PATH = "/api/v1/users/me/delete";
	private static final long KAKAO_ID = 83060201L;
	private static final String NICKNAME = "탈퇴통합회원";
	private static final String PHONE = "01083602011";
	private static final String DETAIL = "테스트전용비공개사유";
	private static final String BODY = "{\"reasonCode\":\"ETC\",\"reasonDetail\":\"" + DETAIL + "\"}";
	private static final Path FILES = Path.of("build", "local-images");

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private DataSource dataSource;
	@Autowired private JsonMapper json;
	@Autowired private Clock clock;
	@MockitoBean private KakaoOAuthClient kakao;
	@MockitoSpyBean private LocalFileUploader uploader;
	@MockitoSpyBean private ClothingRepository clothingRepository;

	private final List<String> keys = new ArrayList<>();
	private final List<Long> memberIds = new ArrayList<>();
	private final List<Long> clothingIds = new ArrayList<>();
	private final List<Long> rentalIds = new ArrayList<>();
	private Long reasonFloor;
	private Long savedReasonId;
	private Long userId;
	private Long otherId;
	private String authorization;
	private String profileKey;
	private LocalDate today;

	@BeforeEach
	void setUp() {
		// 사유는 회원 ID가 없으므로 이 요청 전까지 저장된 행과 구분한다.
		reasonFloor = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM user_delete_reasons", Long.class);
		today = LocalDate.now(clock);
		profileKey = upload("profiles");
		userId = member(KAKAO_ID, NICKNAME, profileKey, UserRole.ADMIN);
		otherId = member(KAKAO_ID + 1, "탈퇴상대회원", null, UserRole.USER);

		// 비식별 처리 대상 필드를 모두 채우고 지역은 기본값과 다르게 둔다.
		jdbc.update("""
				UPDATE users SET region_id = 1, suspend_reason = '이전 정지', suspended_at = NOW() - INTERVAL 3 DAY,
				    suspended_until = NOW() - INTERVAL 1 DAY, delete_reason = '이전 사유' WHERE id = ?
				""", userId);
		authorization = "Bearer " + members.login(Long.toString(KAKAO_ID)).accessToken();
		when(kakao.unlink(KAKAO_ID)).thenReturn(KakaoUnlinkResult.UNLINKED);
	}

	@AfterEach
	void cleanUp() throws Exception {
		// 실패한 요청에서 살아남은 실제 파일과 삭제 대기 행도 테스트가 만든 키로만 정리한다.
		for (String key : keys) {
			Files.deleteIfExists(FILES.resolve(key));
			jdbc.update("DELETE FROM file_deletion_tasks WHERE image_key = ?", key);
		}
		if (savedReasonId != null) {
			jdbc.update("DELETE FROM user_delete_reasons WHERE id = ?", savedReasonId);
		}

		// 커밋된 거래와 옷을 참조하는 행부터 지운다.
		for (Long id : memberIds) {
			jdbc.update("DELETE FROM notifications WHERE user_id = ?", id);
		}
		for (Long id : rentalIds) {
			jdbc.update("DELETE FROM reports WHERE rental_id = ?", id);
			jdbc.update("DELETE FROM rental_photos WHERE rental_id = ?", id);
			jdbc.update("DELETE FROM rental_status_logs WHERE rental_id = ?", id);
			jdbc.update("DELETE FROM rentals WHERE id = ?", id);
		}
		for (Long id : clothingIds) {
			jdbc.update("DELETE FROM clothing_photos WHERE clothing_id = ?", id);
			jdbc.update("DELETE FROM clothes WHERE id = ?", id);
		}
		for (Long id : memberIds) {
			jdbc.update("DELETE FROM images WHERE uploader_id = ?", id);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", id);
			jdbc.update("DELETE FROM users WHERE id = ?", id);
		}
	}

	static Stream<Arguments> reasons() {
		// 네 코드와 기타 입력의 생략·공백·앞뒤 공백, 코드포인트 경계를 나눠 검증한다.
		return Stream.of(
				Arguments.of("NO_DESIRED_CLOTHES", null, null),
				Arguments.of("RENTAL_PROCESS_DIFFICULT", null, null),
				Arguments.of("USING_ANOTHER_SERVICE", null, null),
				Arguments.of("ETC", null, null),
				Arguments.of("ETC", "  \t　", null),
				Arguments.of("ETC", "　 여러 단계가 어려워요  ", "여러 단계가 어려워요"),
				Arguments.of("ETC", "옷".repeat(500), "옷".repeat(500)),
				Arguments.of("ETC", "👕".repeat(500), "👕".repeat(500)),
				Arguments.of("NO_DESIRED_CLOTHES", "무시할 사유", null),
				Arguments.of("USING_ANOTHER_SERVICE", "👕".repeat(501), null));
	}

	@ParameterizedTest(name = "{index} - {0}")
	@MethodSource("reasons")
	@DisplayName("사유는 회원 식별자 없이 코드·기타 입력·탈퇴 날짜만 한 건 저장한다")
	void savesAnonymousReason(String code, String input, String expected) throws Exception {
		String body = json.writeValueAsString(input == null ? Map.of("reasonCode", code)
				: Map.of("reasonCode", code, "reasonDetail", input));
		assertSuccess(body);

		// DB에서 전체 열을 읽어 회원이나 시각이 함께 저장되지 않는지도 확인한다.
		assertThat(reasonsSinceRequest()).singleElement().satisfies(row -> {
			assertThat(row).containsOnlyKeys("id", "reason_code", "reason_detail", "deleted_on");
			assertThat(row.get("reason_code")).isEqualTo(code);
			assertThat(row.get("reason_detail")).isEqualTo(expected);
			assertThat(LocalDate.parse(row.get("deleted_on").toString())).isBetween(today, LocalDate.now(clock));
		});
	}

	@ParameterizedTest
	@ValueSource(strings = {"{}", "{\"reasonCode\":null,\"reasonDetail\":null}", "{\"reasonDetail\":\"무시할 사유\"}"})
	@DisplayName("사유가 없으면 탈퇴에 성공하고 사유 행을 만들지 않는다")
	void acceptsNoReason(String body) throws Exception {
		assertSuccess(body);
		assertThat(reasonsSinceRequest()).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {"UNKNOWN", "etc", "", "  ", " ETC "})
	@DisplayName("정의되지 않았거나 형식이 다른 코드는 USER_400_2로 거절한다")
	void rejectsInvalidReasonCode(String code) throws Exception {
		assertInvalid(json.writeValueAsString(Map.of("reasonCode", code)));
	}

	@ParameterizedTest
	@ValueSource(strings = {"옷", "👕"})
	@DisplayName("기타 입력이 한글이나 이모지 501자이면 USER_400_2로 거절한다")
	void rejectsOverlongReason(String character) throws Exception {
		assertInvalid(json.writeValueAsString(Map.of("reasonCode", "ETC", "reasonDetail", character.repeat(501))));
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"{\"reasonCode\":"})
	@DisplayName("본문 누락과 깨진 JSON은 GLOBAL_400_2로 거절한다")
	void rejectsMissingOrMalformedBody(String body) throws Exception {
		assertError(body, 400, "GLOBAL_400_2", "HTTP 요청 바디 형식이 올바르지 않습니다.");
		verifyNoInteractions(kakao);
		assertThat(reasonsSinceRequest()).isEmpty();
		assertThat(memberRow().get("status")).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("개인정보와 세션을 지우고 거래 증빙을 남긴 뒤 커밋된 파일만 삭제한다")
	void anonymizesAndCleansUpBeforeUnlinkThenDeletesFilesAfterCommit(CapturedOutput output) throws Exception {
		Scenario scenario = scenario();
		var before = memberRow();
		var evidence = evidence(scenario.completed());
		var other = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", otherId);
		List<String> committedDeletes = new ArrayList<>();

		// 연결 끊기 직전에는 같은 트랜잭션에서 정리가 보이고 외부 연결에는 아직 보이지 않아야 한다.
		when(kakao.unlink(KAKAO_ID)).thenAnswer(invocation -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
			assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
					.isEqualTo(java.sql.Connection.TRANSACTION_READ_COMMITTED);
			assertAnonymized(before);
			assertCleaned(scenario);
			assertThat(reasonsSinceRequest()).hasSize(1);
			assertThat(pendingKeys()).containsExactlyInAnyOrder(profileKey, scenario.removedKey());
			assertThat(committedStatus()).isEqualTo("ACTIVE");
			assertFilesPresent();
			return KakaoUnlinkResult.UNLINKED;
		});

		// 파일을 지우는 순간 별도 연결에서 이미 탈퇴 커밋을 읽을 수 있어야 한다.
		doAnswer(invocation -> {
			assertThat(committedStatus()).isEqualTo("DELETED");
			committedDeletes.add(invocation.getArgument(0, String.class));
			return invocation.callRealMethod();
		}).when(uploader).delete(anyString());
		assertSuccess(BODY);

		// 커밋 후에도 완료 거래·이력·거래 사진·해결된 신고와 다른 회원의 알림은 남는다.
		assertAnonymized(before);
		assertCleaned(scenario);
		assertThat(evidence(scenario.completed())).isEqualTo(evidence);
		assertThat(jdbc.queryForMap("SELECT * FROM users WHERE id = ?", otherId)).isEqualTo(other);
		assertThat(committedDeletes).containsExactlyInAnyOrder(profileKey, scenario.removedKey());
		assertThat(pendingKeys()).isEmpty();
		assertThat(FILES.resolve(profileKey)).doesNotExist();
		assertThat(FILES.resolve(scenario.removedKey())).doesNotExist();
		assertThat(FILES.resolve(scenario.retainedKey())).exists();
		assertThat(FILES.resolve(scenario.checkpointKey())).exists();
		assertPrivateLog(output);
	}

	@Test
	@DisplayName("탈퇴 직후 다른 회원이 기존 닉네임을 프로필 수정으로 사용할 수 있다")
	void releasesNicknameImmediately() throws Exception {
		String otherToken = members.login(Long.toString(KAKAO_ID + 1)).accessToken();
		assertSuccess("{}");
		mvc.perform(multipart(HttpMethod.PATCH, "/api/v1/users/me")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
						.part(new MockPart("nickname", NICKNAME.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.nickname").value(NICKNAME));
		assertThat(users.findById(otherId).orElseThrow().getNickname()).isEqualTo(NICKNAME);
	}

	@ParameterizedTest(name = "{0} - {1}")
	@CsvSource({"OWNER, ACCEPTED", "OWNER, HANDED_OVER", "OWNER, RECEIVED", "OWNER, RETURNED",
			"BORROWER, ACCEPTED", "BORROWER, HANDED_OVER", "BORROWER, RECEIVED", "BORROWER, RETURNED"})
	@DisplayName("빌린 쪽과 빌려준 쪽의 진행 중 거래는 모두 USER_409_1로 거절한다")
	void rejectsInProgressRental(String role, String status) throws Exception {
		scenario();
		boolean owner = role.equals("OWNER");
		Long lender = owner ? userId : otherId;
		rental(clothing(lender), lender, owner ? otherId : userId, status);
		assertBlocked("USER_409_1", "진행 중인 거래가 있어 탈퇴할 수 없습니다.");
	}

	@ParameterizedTest(name = "{0} - {1}")
	@CsvSource({"true, RECEIVED", "false, RECEIVED", "true, REVIEWING", "false, REVIEWING"})
	@DisplayName("신고한 회원과 신고당한 회원 모두 처리 중 신고가 있으면 USER_409_2로 거절한다")
	void rejectsOpenReport(boolean reporter, String status) throws Exception {
		Scenario scenario = scenario();
		report(scenario.completed(), reporter ? userId : otherId, status);
		assertBlocked("USER_409_2", "처리 중인 신고가 있어 탈퇴할 수 없습니다.");
	}

	@Test
	@DisplayName("처리 중 신고와 진행 중 거래가 함께 있으면 거래 오류가 우선이다")
	void prioritizesRentalOverReport() throws Exception {
		Scenario scenario = scenario();
		report(scenario.completed(), otherId, "REVIEWING");
		rental(clothing(otherId), otherId, userId, "ACCEPTED");
		assertBlocked("USER_409_1", "진행 중인 거래가 있어 탈퇴할 수 없습니다.");
	}

	@Test
	@DisplayName("해결된 신고와 다른 회원들 사이의 처리 중 신고는 탈퇴에 영향을 주지 않는다")
	void ignoresUnrelatedReports() throws Exception {
		Scenario scenario = scenario();
		Long thirdId = member(KAKAO_ID + 2, "탈퇴무관회원", null, UserRole.USER);
		Long unrelated = rental(clothing(otherId), otherId, thirdId, "COMPLETED");
		report(unrelated, thirdId, "RECEIVED");
		var unrelatedBefore = evidence(unrelated);
		var completedBefore = evidence(scenario.completed());

		assertSuccess("{}");
		assertThat(evidence(unrelated)).isEqualTo(unrelatedBefore);
		assertThat(evidence(scenario.completed())).isEqualTo(completedBefore);
	}

	@Test
	@DisplayName("이미 연결이 끊긴 카카오 계정도 정상적으로 탈퇴한다")
	void acceptsAlreadyUnlinked() throws Exception {
		when(kakao.unlink(KAKAO_ID)).thenReturn(KakaoUnlinkResult.ALREADY_UNLINKED);
		assertSuccess("{}");
		assertThat(memberRow().get("status")).isEqualTo("DELETED");
	}

	@Test
	@DisplayName("카카오 오류는 USER_502_1로 반환하고 사유·신청·옷·세션·파일을 모두 복원한다")
	void rollsBackWhenUnlinkFails(CapturedOutput output) throws Exception {
		Scenario scenario = scenario();
		var member = memberRow();
		var before = snapshot();
		when(kakao.unlink(KAKAO_ID)).thenAnswer(invocation -> {
			// 실제 정리가 끝난 직후 실패시켜 변경 전과 같은 결과만으로 통과하지 않게 한다.
			assertAnonymized(member);
			assertCleaned(scenario);
			assertThat(reasonsSinceRequest()).hasSize(1);
			assertThat(pendingKeys()).containsExactlyInAnyOrder(profileKey, scenario.removedKey());
			throw new RestClientException("카카오비공개오류본문");
		});

		assertUnlinkFailure(before);
		verify(kakao).unlink(KAKAO_ID);
		verifyNoMoreInteractions(kakao);
		assertPrivateLog(output);
	}

	@Test
	@DisplayName("시간 초과로 롤백된 뒤 같은 토큰으로 다시 요청해 -101을 받으면 한 번만 탈퇴한다")
	void retriesWithSameTokenAfterTimeout() throws Exception {
		Scenario scenario = scenario();
		var before = snapshot();
		when(kakao.unlink(KAKAO_ID))
				.thenThrow(new ResourceAccessException("시간 초과", new SocketTimeoutException()))
				.thenReturn(KakaoUnlinkResult.ALREADY_UNLINKED);

		// 첫 HTTP 요청 안에서는 시간 초과를 재시도하지 않는다.
		assertUnlinkFailure(before);
		verify(kakao).unlink(KAKAO_ID);

		// 같은 Authorization을 재사용하고 두 번째 요청의 사유와 파일 삭제만 커밋한다.
		successResponse(BODY);
		verify(kakao, times(2)).unlink(KAKAO_ID);
		verifyNoMoreInteractions(kakao);
		assertThat(reasonsSinceRequest()).hasSize(1);
		assertThat(memberRow().get("status")).isEqualTo("DELETED");
		assertCleaned(scenario);
		verify(uploader).delete(profileKey);
		verify(uploader).delete(scenario.removedKey());
		assertThat(FILES.resolve(profileKey)).doesNotExist();
		assertThat(FILES.resolve(scenario.removedKey())).doesNotExist();
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@DisplayName("회원 잠금 뒤 옷 목록이 달라지면 트랜잭션을 한 번만 새로 시작한다")
	void retriesChangedClothingIdsOnlyOnce(boolean changesAgain) throws Exception {
		Long id = clothing(userId);
		List<Integer> outcomes = new ArrayList<>();
		AtomicInteger reads = new AtomicInteger();

		// 첫 조회에서만 새 옷이 안 보이도록 한다. 재시도도 실패하는 경우는 같은 차이를 한 번 더 만든다.
		doAnswer(invocation -> {
			int read = reads.incrementAndGet();
			if (read == 1 || read == 3) {
				TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
					@Override
					public void afterCompletion(int status) {
						outcomes.add(status);
					}
				});
			}
			return read == 1 || (changesAgain && read == 3) ? List.of() : List.of(id);
		}).when(clothingRepository).findAllIdsByOwnerId(userId);

		if (changesAgain) {
			// 재확인에 두 번 실패하면 더 이상 시도하지 않고 아무 변경도 남기지 않는다.
			var before = snapshot();
			request(BODY).andExpect(status().isInternalServerError());
			assertThat(reads.get()).isEqualTo(4);
			assertThat(outcomes).containsExactly(TransactionSynchronization.STATUS_ROLLED_BACK,
					TransactionSynchronization.STATUS_ROLLED_BACK);
			assertUnchanged(before);
			verifyNoInteractions(kakao);
		} else {
			// 다시 읽은 옷을 정리한 두 번째 트랜잭션만 커밋한다.
			assertSuccess(BODY);
			assertThat(outcomes).containsExactly(TransactionSynchronization.STATUS_ROLLED_BACK,
					TransactionSynchronization.STATUS_COMMITTED);
			assertThat(jdbc.queryForList("SELECT id FROM clothes WHERE id = ?", id)).isEmpty();
			assertThat(reasonsSinceRequest()).hasSize(1);
		}
	}

	private ResultActions request(String body) throws Exception {
		var request = post(PATH).header(HttpHeaders.AUTHORIZATION, authorization).contentType(MediaType.APPLICATION_JSON);
		if (body != null) {
			request.content(body);
		}
		ResultActions response = mvc.perform(request);
		// 익명 사유는 성공 요청이 남긴 단일 행의 PK만 기록해 테스트 종료 시 제거한다.
		if (response.andReturn().getResponse().getStatus() == 200) {
			var reasons = reasonsSinceRequest();
			if (reasons.size() == 1) {
				savedReasonId = ((Number) reasons.get(0).get("id")).longValue();
			}
		}
		return response;
	}

	private void assertSuccess(String body) throws Exception {
		successResponse(body);
		verify(kakao).unlink(KAKAO_ID);
		verifyNoMoreInteractions(kakao);
	}

	private void successResponse(String body) throws Exception {
		request(body).andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.timestamp").value(matchesPattern("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")))
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.httpStatus").value(200))
				.andExpect(jsonPath("$.message").value("호출에 성공했습니다."))
				.andExpect(jsonPath("$.data").hasJsonPath())
				.andExpect(jsonPath("$.data").value(nullValue()));
	}

	private void assertError(String body, int httpStatus, String code, String message) throws Exception {
		request(body).andExpect(status().is(httpStatus))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.code").value(code))
				.andExpect(jsonPath("$.httpStatus").value(httpStatus))
				.andExpect(jsonPath("$.message").value(message))
				.andExpect(jsonPath("$.data").hasJsonPath())
				.andExpect(jsonPath("$.data").value(nullValue()));
	}

	private void assertInvalid(String body) throws Exception {
		var before = snapshot();
		assertError(body, 400, "USER_400_2", "탈퇴 사유를 확인해 주세요.");
		verifyNoInteractions(kakao);
		verify(clothingRepository, never()).findAllIdsByOwnerId(userId);
		assertUnchanged(before);
	}

	private void assertBlocked(String code, String message) throws Exception {
		var before = snapshot();
		assertError(BODY, 409, code, message);
		verifyNoInteractions(kakao);
		assertUnchanged(before);
	}

	private void assertUnlinkFailure(Map<String, Object> before) throws Exception {
		assertError(BODY, 502, "USER_502_1", "카카오 연결을 끊지 못했습니다. 잠시 후 다시 시도해 주세요.");
		assertUnchanged(before);
	}

	private void assertUnchanged(Map<String, Object> before) throws Exception {
		// DB와 실제 파일을 모두 대조한 뒤 로그인 없이 원래 토큰으로 보호된 API를 호출한다.
		assertThat(snapshot()).isEqualTo(before);
		assertFilesPresent();
		verify(uploader, never()).delete(anyString());
		mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(userId.intValue()));
	}

	private void assertAnonymized(Map<String, Object> before) {
		// PK와 가입 시각은 유지하고 정지 이력·동의·식별 정보·관리자 권한은 즉시 제거한다.
		var after = memberRow();
		assertThat(after).containsEntry("id", userId).containsEntry("created_at", before.get("created_at"))
				.containsEntry("status", "DELETED").containsEntry("region_id", 14).containsEntry("role", "USER");
		for (String field : List.of("kakao_id", "nickname", "phone", "profile_image_key", "terms_agreed_at",
				"privacy_agreed_at", "suspend_reason", "suspended_at", "suspended_until", "delete_reason")) {
			assertThat(before.get(field)).as(field).isNotNull();
			assertThat(after).containsEntry(field, null);
		}
		assertThat(after.get("deleted_at")).isNotNull();
		assertThat(jdbc.queryForList("SELECT id FROM refresh_tokens WHERE user_id = ?", userId)).isEmpty();
	}

	private void assertCleaned(Scenario scenario) {
		// 내 알림만 지우고 신청 방향에 따라 대여자 취소 또는 시스템 무효로 종료한다.
		assertThat(jdbc.queryForList("SELECT id FROM notifications WHERE user_id = ?", userId)).isEmpty();
		assertThat(jdbc.queryForList("SELECT id FROM notifications WHERE user_id = ?", otherId)).hasSize(1);
		assertThat(jdbc.queryForMap("SELECT status, canceled_by FROM rentals WHERE id = ?", scenario.outgoing()))
				.containsEntry("status", "CANCELED").containsEntry("canceled_by", "BORROWER");
		assertThat(jdbc.queryForObject("SELECT status FROM rentals WHERE id = ?", String.class, scenario.incoming()))
				.isEqualTo("INVALIDATED");
		assertThat(jdbc.queryForMap("""
				SELECT actor_type, actor_id, reason FROM rental_status_logs
				WHERE rental_id = ? AND to_status = 'INVALIDATED'
				""", scenario.incoming())).containsEntry("actor_type", "SYSTEM").containsEntry("actor_id", null)
				.containsEntry("reason", "대여할 수 없는 옷으로 변경됨");

		// 이력 없는 옷과 그 이미지 행은 지우고 신청·완료 이력이 있는 두 옷은 숨긴다.
		assertThat(jdbc.queryForList("SELECT id FROM clothes WHERE owner_id = ? AND deleted_at IS NOT NULL",
				Long.class, userId)).containsExactlyInAnyOrder(scenario.requestedClothing(), scenario.completedClothing());
		assertThat(jdbc.queryForList("SELECT id FROM clothes WHERE id = ?", scenario.unused())).isEmpty();
		assertThat(jdbc.queryForList("SELECT image_key FROM images WHERE uploader_id = ?", String.class, userId))
				.containsExactlyInAnyOrder(scenario.retainedKey(), scenario.checkpointKey());
		assertThat(jdbc.queryForList("SELECT image_key FROM clothing_photos WHERE clothing_id = ?", String.class,
				scenario.completedClothing())).containsExactly(scenario.retainedKey());
	}

	private void assertFilesPresent() {
		for (String key : keys) {
			assertThat(FILES.resolve(key)).isRegularFile().hasBinaryContent(new byte[] {1, 2, 3});
		}
	}

	private void assertPrivateLog(CapturedOutput output) {
		// 외부 예외 본문과 요청 DTO, 회원 식별 정보는 성공·실패 모두 로그에서 제외한다.
		assertThat(output.getAll()).doesNotContain(Long.toString(KAKAO_ID), NICKNAME, PHONE, authorization.substring(7),
				"카카오비공개오류본문", DETAIL, "reasonDetail", "reasonCode", "UserDeleteRequest");
		for (String key : keys) {
			assertThat(output.getAll()).doesNotContain(key);
		}
	}

	private String committedStatus() throws Exception {
		// 요청 스레드에 묶인 JdbcTemplate과 달리 새 연결은 커밋된 상태만 읽는다.
		try (var connection = dataSource.getConnection();
				var statement = connection.prepareStatement("SELECT status FROM users WHERE id = ?")) {
			statement.setLong(1, userId);
			try (var result = statement.executeQuery()) {
				assertThat(result.next()).isTrue();
				return result.getString(1);
			}
		}
	}

	private Map<String, Object> memberRow() {
		return jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
	}

	private List<Map<String, Object>> reasonsSinceRequest() {
		return jdbc.queryForList("SELECT * FROM user_delete_reasons WHERE id > ? ORDER BY id", reasonFloor);
	}

	private List<String> pendingKeys() {
		return jdbc.queryForList("SELECT image_key FROM file_deletion_tasks ORDER BY id", String.class)
				.stream().filter(keys::contains).toList();
	}

	private Map<String, Object> snapshot() {
		// 상태값뿐 아니라 기존 이력·시각·로그인 행과 새로 생긴 삭제 작업까지 비교한다.
		return Map.of("member", memberRow(),
				"session", jdbc.queryForList("SELECT * FROM refresh_tokens WHERE user_id = ?", userId),
				"notifications", jdbc.queryForList("SELECT * FROM notifications WHERE user_id IN (?, ?) ORDER BY id", userId, otherId),
				"clothes", jdbc.queryForList("SELECT * FROM clothes WHERE owner_id IN (?, ?) ORDER BY id", userId, otherId),
				"photos", jdbc.queryForList("""
						SELECT p.* FROM clothing_photos p JOIN clothes c ON c.id = p.clothing_id
						WHERE c.owner_id IN (?, ?) ORDER BY p.id
						""", userId, otherId),
				"images", jdbc.queryForList("SELECT * FROM images WHERE uploader_id = ? ORDER BY id", userId),
				"rentals", rentalIds.stream().map(this::evidence).toList(),
				"reasons", reasonsSinceRequest(), "tasks", pendingKeys());
	}

	private List<List<Map<String, Object>>> evidence(Long rentalId) {
		return List.of(jdbc.queryForList("SELECT * FROM rentals WHERE id = ?", rentalId),
				jdbc.queryForList("SELECT * FROM rental_status_logs WHERE rental_id = ? ORDER BY id", rentalId),
				jdbc.queryForList("SELECT * FROM rental_photos WHERE rental_id = ? ORDER BY id", rentalId),
				jdbc.queryForList("SELECT * FROM reports WHERE rental_id = ? ORDER BY id", rentalId));
	}

	private record Scenario(Long unused, Long requestedClothing, Long completedClothing, Long incoming, Long outgoing,
			Long completed, String removedKey, String retainedKey, String checkpointKey) {
	}

	private Scenario scenario() {
		// 미거래 옷, 양방향 신청, 완료 거래를 함께 만들어 한 요청에서 삭제와 보존을 비교한다.
		Long unused = clothing(userId);
		String removedKey = clothingPhoto(unused);
		Long requested = clothing(userId);
		Long incoming = rental(requested, userId, otherId, "REQUESTED");
		Long outgoing = rental(clothing(otherId), otherId, userId, "REQUESTED");
		Long retained = clothing(userId);
		String retainedKey = clothingPhoto(retained);
		Long completed = rental(retained, userId, otherId, "COMPLETED");

		// 실제 거래 사진과 해결된 신고, 거래 양쪽의 알림까지 남긴다.
		String checkpointKey = linkedImage("rentals");
		jdbc.update("""
				INSERT INTO rental_photos (rental_id, uploader_id, stage, photo_part, image_key, sort_order,
				    server_received_at, created_at, updated_at)
				VALUES (?, ?, 'HANDOVER', 'FRONT', ?, 0, NOW(6), NOW(6), NOW(6))
				""", completed, userId, checkpointKey);
		report(completed, userId, "RESOLVED");
		for (Long id : List.of(userId, otherId)) {
			jdbc.update("""
					INSERT INTO notifications (user_id, rental_id, type, created_at, updated_at)
					VALUES (?, ?, 'REQUEST_ARRIVED', NOW(6), NOW(6))
					""", id, incoming);
		}
		return new Scenario(unused, requested, retained, incoming, outgoing, completed, removedKey, retainedKey, checkpointKey);
	}

	private Long member(long kakaoId, String nickname, String profileImageKey, UserRole role) {
		User user = User.builder().kakaoId(Long.toString(kakaoId)).nickname(nickname).phone(PHONE)
				.profileImageKey(profileImageKey).role(role).build();
		user.recordRequiredAgreements(LocalDateTime.now(clock).minusMonths(1));
		Long id = users.saveAndFlush(user).getId();
		memberIds.add(id);
		return id;
	}

	private Long clothing(Long ownerId) {
		Long id = insert("""
				INSERT INTO clothes (owner_id, region_id, title, category, size, total_length, rental_fee,
				    laundry_by, laundry_method, status, created_at, updated_at)
				VALUES (?, 14, '셔츠', 'TOP', 'M', 60, 10000, 'BORROWER', 'DRY_CLEAN', 'AVAILABLE', NOW(6), NOW(6))
				""", ownerId);
		clothingIds.add(id);
		return id;
	}

	private Long rental(Long clothingId, Long ownerId, Long borrowerId, String status) {
		// 대기 신청은 기한 안에 두고 완료 거래는 과거 날짜로 준비한다.
		boolean completed = status.equals("COMPLETED");
		LocalDate start = today.plusDays(completed ? -4 : 3);
		LocalDateTime requested = LocalDateTime.now(clock).minusDays(completed ? 7 : 0);
		Long id = insert("""
				INSERT INTO rentals (clothing_id, owner_id, borrower_id, start_date, end_date, trade_method,
				    applied_rental_fee, applied_laundry_by, applied_laundry_method, status, rules_agreed_at,
				    requested_at, expires_at, completed_at, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, 'DIRECT', 10000, 'BORROWER', 'DRY_CLEAN', ?, ?, ?, ?, ?, NOW(6), NOW(6))
				""", clothingId, ownerId, borrowerId, start, start.plusDays(2), status, requested, requested,
				requested.plusHours(48), completed ? requested.plusDays(6) : null);
		rentalIds.add(id);
		jdbc.update("""
				INSERT INTO rental_status_logs (rental_id, to_status, actor_type, actor_id, created_at, updated_at)
				VALUES (?, 'REQUESTED', 'BORROWER', ?, ?, ?)
				""", id, borrowerId, requested, requested);
		if (completed) {
			jdbc.update("""
					INSERT INTO rental_status_logs (rental_id, from_status, to_status, actor_type, actor_id, created_at, updated_at)
					VALUES (?, 'RETURNED', 'COMPLETED', 'OWNER', ?, NOW(6), NOW(6))
					""", id, ownerId);
		}
		return id;
	}

	private void report(Long rentalId, Long reporterId, String status) {
		jdbc.update("""
				INSERT INTO reports (rental_id, reporter_id, type, content, status, resolved_at, created_at, updated_at)
				VALUES (?, ?, 'ETC', '신고 이력', ?, ?, NOW(6), NOW(6))
				""", rentalId, reporterId, status, status.equals("RESOLVED") ? LocalDateTime.now(clock) : null);
	}

	private String upload(String directory) {
		String key = uploader.upload(new MockMultipartFile("file", "photo.jpg", "image/jpeg", new byte[] {1, 2, 3}), directory);
		keys.add(key);
		return key;
	}

	private String linkedImage(String directory) {
		String key = upload(directory);
		jdbc.update("""
				INSERT INTO images (uploader_id, image_key, server_received_at, linked_at, created_at, updated_at)
				VALUES (?, ?, NOW(6), NOW(6), NOW(6), NOW(6))
				""", userId, key);
		return key;
	}

	private String clothingPhoto(Long id) {
		String key = linkedImage("clothes");
		jdbc.update("""
				INSERT INTO clothing_photos (clothing_id, photo_part, image_key, sort_order, server_received_at, created_at, updated_at)
				VALUES (?, 'FRONT', ?, 0, NOW(6), NOW(6), NOW(6))
				""", id, key);
		return key;
	}

	private Long insert(String sql, Object... values) {
		// 다른 테스트 데이터와 섞이지 않도록 INSERT가 발급한 PK를 바로 받는다.
		GeneratedKeyHolder keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int i = 0; i < values.length; i++) {
				statement.setObject(i + 1, values[i]);
			}
			return statement;
		}, keys);
		return keys.getKey().longValue();
	}
}
