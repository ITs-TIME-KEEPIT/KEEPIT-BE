package com.keepit.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.oauth.kakao.KakaoOAuthClient;
import com.keepit.global.oauth.kakao.KakaoUnlinkResult;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class ProfileUpdateIntegrationTest {

	private static final String PATH = "/api/v1/users/me";
	private static final String NICKNAME = "수정할회원";
	private static final String PHONE = "01012345678";
	private static final String NEW_PHONE = "00123456789";
	private static final String PROFILE_IMAGE_KEY = "profiles/keepit-update-existing.png";
	private static final int REGION_ID = 1;

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private JsonMapper json;
	@MockitoBean private KakaoOAuthClient kakao;

	private final List<Long> createdUserIds = new ArrayList<>();
	private Long memberId;
	private String authorization;

	@BeforeEach
	void setUp() {
		// 사진 키와 기본값이 아닌 지역을 넣어 생략된 필드가 초기화되는지 확인할 수 있게 한다.
		memberId = saveMember("profile-update-integration", NICKNAME, PROFILE_IMAGE_KEY);
		jdbc.update("UPDATE users SET region_id = ? WHERE id = ?", REGION_ID, memberId);
		authorization = authorizationFor("profile-update-integration");
	}

	@AfterEach
	void deleteCreatedMembers() {
		// 커밋된 로그인 세션부터 삭제하고 이 테스트가 만든 회원만 정리한다.
		for (Long userId : createdUserIds) {
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
			jdbc.update("DELETE FROM users WHERE id = ?", userId);
		}
	}

	@Test
	@DisplayName("전화번호만 수정하면 나머지 프로필을 유지하고 다른 회원 응답에는 전화번호를 노출하지 않는다")
	void updatesOnlyPhoneAndReturnsTheSameDataAsGet() throws Exception {
		// 전화번호만 보내고 PATCH 응답에 저장된 프로필의 모든 필드가 있는지 확인한다.
		byte[] patchResponse = mvc.perform(updateRequest().part(textPart("phone", NEW_PHONE)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(memberId.intValue()))
				.andExpect(jsonPath("$.data.nickname").value(NICKNAME))
				.andExpect(jsonPath("$.data.profileImageUrl").value(endsWith("/" + PROFILE_IMAGE_KEY)))
				.andExpect(jsonPath("$.data.region.regionId").value(REGION_ID))
				.andExpect(jsonPath("$.data.region.sido").value("서울"))
				.andExpect(jsonPath("$.data.region.sigungu").value("종로구"))
				.andExpect(jsonPath("$.data.phone").value(NEW_PHONE))
				.andExpect(jsonPath("$.data.clothesCount").value(0))
				.andExpect(jsonPath("$.data.inProgressRentalCount").value(0))
				.andExpect(jsonPath("$.data.completedRentalCount").value(0))
				.andReturn().getResponse().getContentAsByteArray();

		// 새 GET의 data 전체와 DB를 조회해 PATCH 응답이 커밋 결과와 일치하는지 확인한다.
		byte[] getResponse = mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andReturn().getResponse().getContentAsByteArray();
		JsonNode updatedData = json.readTree(patchResponse).path("data");
		assertThat(updatedData).isEqualTo(json.readTree(getResponse).path("data"));
		assertSavedProfile(NICKNAME, NEW_PHONE);

		// 다른 회원이 공개 프로필을 조회해도 phone 키가 응답에 포함되지 않는다.
		saveMember("profile-update-viewer", "조회회원", null);
		mvc.perform(get("/api/v1/users/{userId}", memberId)
						.header(HttpHeaders.AUTHORIZATION, authorizationFor("profile-update-viewer")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(memberId.intValue()))
				.andExpect(jsonPath("$.data.phone").doesNotHaveJsonPath());
	}

	@ParameterizedTest(name = "입력 닉네임 [{0}]")
	@ValueSource(strings = {NICKNAME, "  " + NICKNAME + "  "})
	@DisplayName("현재 닉네임을 그대로 또는 양끝에 공백을 붙여 제출해도 다시 저장할 수 있다")
	void acceptsTheMembersCurrentNickname(String nickname) throws Exception {
		// 정규화한 값이 본인 닉네임이면 중복 오류 없이 원래 값을 유지한다.
		mvc.perform(updateRequest().part(textPart("nickname", nickname)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.nickname").value(NICKNAME));
		assertSavedProfile(NICKNAME, PHONE);
	}

	@Test
	@DisplayName("다른 회원의 닉네임과 대소문자만 달라도 저장할 수 있다")
	void acceptsNicknameDifferingOnlyByCase() throws Exception {
		// 다른 회원이 대문자가 섞인 닉네임을 먼저 점유한다.
		Long otherId = saveMember("profile-update-uppercase", "Mint", null);
		Map<String, Object> otherBefore = storedMember(otherId);

		// 요청자의 소문자 닉네임과 상대의 기존 닉네임이 DB에 각각 남는다.
		mvc.perform(updateRequest().part(textPart("nickname", "mint")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.nickname").value("mint"));
		assertSavedProfile("mint", PHONE);
		assertThat(storedMember(otherId)).isEqualTo(otherBefore);
	}

	@ParameterizedTest(name = "닉네임을 점유한 회원 상태 {0}")
	@EnumSource(value = UserStatus.class, names = {"ACTIVE", "SUSPENDED"})
	@DisplayName("활성·정지 회원의 닉네임을 제출하면 409 AUTH_409_2를 반환한다")
	void rejectsNicknamesTakenByActiveOrSuspendedMembers(UserStatus ownerStatus) throws Exception {
		// 다른 회원이 쓰는 닉네임을 준비하고 점유자 상태를 바꾼다.
		Long ownerId = saveMember("profile-update-nickname-owner", "Reserved", null);
		jdbc.update("UPDATE users SET status = ? WHERE id = ?", ownerStatus.name(), ownerId);
		Map<String, Object> ownerBefore = storedMember(ownerId);
		Map<String, Object> memberBefore = storedMember(memberId);

		// 중복 닉네임과 유효한 전화번호를 함께 보내도 어느 회원의 값도 바뀌지 않는다.
		mvc.perform(updateRequest().part(textPart("nickname", "Reserved"), textPart("phone", NEW_PHONE)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("AUTH_409_2"));
		assertThat(storedMember(memberId)).isEqualTo(memberBefore);
		assertThat(storedMember(ownerId)).isEqualTo(ownerBefore);
	}

	@Test
	@DisplayName("탈퇴한 회원이 쓰던 닉네임으로 수정해도 탈퇴 회원의 정보는 바뀌지 않는다")
	void acceptsNicknameReleasedByDeletedMember() throws Exception {
		// 원래 소유자의 실제 탈퇴가 커밋된 직후 다른 회원이 같은 닉네임을 사용한다.
		Long ownerId = saveMember("83080001", "Reserved", null);
		when(kakao.unlink(83080001L)).thenReturn(KakaoUnlinkResult.UNLINKED);
		mvc.perform(post("/api/v1/auth/delete").header(HttpHeaders.AUTHORIZATION, authorizationFor("83080001"))
						.contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk());
		verify(kakao).unlink(83080001L);
		Map<String, Object> ownerBefore = storedMember(ownerId);
		assertThat(ownerBefore).containsEntry("status", "DELETED").containsEntry("nickname", null);

		// 같은 닉네임과 새 전화번호가 요청자에게만 반영되는지 확인한다.
		mvc.perform(updateRequest().part(textPart("nickname", "Reserved"), textPart("phone", NEW_PHONE)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.nickname").value("Reserved"));
		assertSavedProfile("Reserved", NEW_PHONE);
		assertThat(storedMember(ownerId)).isEqualTo(ownerBefore);
	}

	@ParameterizedTest(name = "허용 닉네임 [{1}]")
	@CsvSource({"'  가1  ', 가1", "'  가나AbC12345  ', 가나AbC12345"})
	@DisplayName("양끝 일반 공백을 뺀 닉네임이 2자 또는 10자면 저장한다")
	void acceptsNicknameLengthBoundaries(String nickname, String expectedNickname) throws Exception {
		// 정규화한 최소·최대 길이 닉네임을 응답과 DB에서 확인한다.
		mvc.perform(updateRequest().part(textPart("nickname", nickname)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.nickname").value(expectedNickname));
		assertSavedProfile(expectedNickname, PHONE);
	}

	@ParameterizedTest(name = "허용 전화번호 [{0}]")
	@ValueSource(strings = {"0", "01234567890123456789"})
	@DisplayName("전화번호 1자리와 20자리를 허용하고 앞자리 0을 보존한다")
	void acceptsPhoneLengthBoundaries(String phone) throws Exception {
		// 최소·최대 길이의 0으로 시작하는 값을 문자열 그대로 저장한다.
		mvc.perform(updateRequest().part(textPart("phone", phone)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.phone").value(phone));
		assertSavedProfile(NICKNAME, phone);
	}

	@ParameterizedTest(name = "잘못된 닉네임 [{0}]")
	@EmptySource
	@ValueSource(strings = {"   ", "가", "가나AbC123456", "\t가나", "가나\t", "\u00A0가나", "가 나", "가_나", "가-나", "가１"})
	@DisplayName("길이 또는 문자 규칙을 위반한 닉네임은 400 AUTH_400_2를 반환한다")
	void rejectsInvalidNicknamesWithoutSavingEitherField(String nickname) throws Exception {
		// 실패 전에 저장된 회원 행을 읽는다.
		Map<String, Object> before = storedMember(memberId);

		// 잘못된 닉네임과 함께 보낸 정상 전화번호도 저장되지 않는다.
		mvc.perform(updateRequest().part(textPart("nickname", nickname), textPart("phone", NEW_PHONE)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AUTH_400_2"));
		assertThat(storedMember(memberId)).isEqualTo(before);
	}

	@ParameterizedTest(name = "잘못된 전화번호 [{0}]")
	@EmptySource
	@ValueSource(strings = {"012345678901234567890", " 0101234", "0101234 ", "010\t1234", "010-1234", "+8210", "１２３", "01a02"})
	@DisplayName("길이 또는 문자 규칙을 위반한 전화번호는 400 AUTH_400_3을 반환한다")
	void rejectsInvalidPhonesWithoutSavingEitherField(String phone) throws Exception {
		// 실패 전에 저장된 회원 행을 읽는다.
		Map<String, Object> before = storedMember(memberId);

		// 잘못된 전화번호와 함께 보낸 정상 닉네임도 저장되지 않는다.
		mvc.perform(updateRequest().part(textPart("nickname", "새이름"), textPart("phone", phone)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AUTH_400_3"));
		assertThat(storedMember(memberId)).isEqualTo(before);
	}

	@Test
	@DisplayName("세 수정 항목을 모두 생략하면 400 USER_400_1을 반환한다")
	void rejectsPatchWithoutParts() throws Exception {
		// 파트가 없는 multipart 요청은 거절되고 회원 정보는 그대로 남는다.
		assertMissingUpdateFields(updateRequest());
	}

	@Test
	@DisplayName("미선택 사진 파트만 보내면 400 USER_400_1을 반환한다")
	void rejectsPatchWithOnlyAnUnselectedImage() throws Exception {
		// 파일명과 내용이 모두 빈 브라우저 입력은 수정 항목으로 세지 않는다.
		MockMultipartFile unselectedImage = new MockMultipartFile("profileImage", "", "application/octet-stream", new byte[0]);
		assertMissingUpdateFields(updateRequest().file(unselectedImage));
	}

	@Test
	@DisplayName("닉네임만 수정하면 하이픈이 있는 기존 전화번호도 보존한다")
	void preservesLegacyPhoneWhenOmitted() throws Exception {
		// 과거 형식의 전화번호가 저장된 회원을 준비한다.
		String legacyPhone = "010-1234-5678";
		jdbc.update("UPDATE users SET phone = ? WHERE id = ?", legacyPhone, memberId);

		// 생략한 전화번호는 재검증 없이 커밋 후에도 그대로 남는다.
		mvc.perform(updateRequest().part(textPart("nickname", "새이름")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.nickname").value("새이름"))
				.andExpect(jsonPath("$.data.phone").value(legacyPhone));
		assertSavedProfile("새이름", legacyPhone);
	}

	private Long saveMember(String kakaoId, String nickname, String profileImageKey) {
		Long userId = users.saveAndFlush(User.builder().kakaoId(kakaoId).nickname(nickname).phone(PHONE)
				.profileImageKey(profileImageKey).build()).getId();
		createdUserIds.add(userId);
		return userId;
	}

	private String authorizationFor(String kakaoId) {
		return "Bearer " + members.login(kakaoId).accessToken();
	}

	private MockMultipartHttpServletRequestBuilder updateRequest() {
		return multipart(HttpMethod.PATCH, PATH).header(HttpHeaders.AUTHORIZATION, authorization);
	}

	private MockPart textPart(String name, String value) {
		return new MockPart(name, value.getBytes(StandardCharsets.UTF_8));
	}

	private Map<String, Object> storedMember(Long userId) {
		return jdbc.queryForMap("SELECT * FROM users WHERE id = ?", userId);
	}

	private void assertSavedProfile(String nickname, String phone) {
		assertThat(storedMember(memberId))
				.containsEntry("nickname", nickname)
				.containsEntry("phone", phone)
				.containsEntry("profile_image_key", PROFILE_IMAGE_KEY)
				.containsEntry("region_id", REGION_ID);
	}

	private void assertMissingUpdateFields(MockMultipartHttpServletRequestBuilder request) throws Exception {
		Map<String, Object> before = storedMember(memberId);
		mvc.perform(request)
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("USER_400_1"));
		assertThat(storedMember(memberId)).isEqualTo(before);
	}
}
