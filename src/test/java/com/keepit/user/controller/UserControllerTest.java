package com.keepit.user.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import com.keepit.user.service.ProfileService;
import com.keepit.user.service.UserDeleteService;
import jakarta.persistence.EntityManager;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@Transactional
class UserControllerTest {

	private static final String PATH = "/api/v1/users/{userId}";
	private static final String REQUESTER_NICKNAME = "조회요청회원";
	private static final String TARGET_NICKNAME = "조회대상회원";

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private EntityManager em;
	@MockitoSpyBean private ProfileService profileService;
	@MockitoBean private UserDeleteService userDeleteService;

	private Long requesterId;
	private String authorization;

	@BeforeEach
	void setUp() {
		// 실제 로그인 세션으로 인증하고 회원 조회는 DB에서 다시 시작하게 한다.
		requesterId = saveMember("public-profile-requester", REQUESTER_NICKNAME, "01012345678");
		authorization = "Bearer " + members.login("public-profile-requester").accessToken();
		em.flush();
		em.clear();
	}

	@Test
	@DisplayName("내 프로필 경로는 로그인한 회원의 프로필을 조회한다")
	void routesMeToTheAuthenticatedMembersProfile() throws Exception {
		// 실제 로그인 토큰으로 요청해 내 프로필 경로가 정상 응답하는지 확인한다.
		mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(requesterId.intValue()));

		// 인증된 회원 ID를 내 프로필 서비스에만 전달했는지 확인한다.
		verify(profileService).getMyProfile(requesterId);
		verify(profileService, never()).getUserProfile(any());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@DisplayName("회원 ID로 조회하면 가입 시각과 활동 요약을 반환하고 전화번호 키는 제공하지 않는다")
	void returnsOnlyPublicProfileFields(boolean ownProfile) throws Exception {
		Long targetId = ownProfile ? requesterId : saveMember("public-profile-target", TARGET_NICKNAME, "01098765432");
		String nickname = ownProfile ? REQUESTER_NICKNAME : TARGET_NICKNAME;
		// 조회 대상 회원의 DB 생성 시각을 API와 같은 ISO 형식으로 비교한다.
		String createdAt = users.findById(targetId).orElseThrow().getCreatedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);

		mvc.perform(get(PATH, targetId).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.userId").value(targetId.intValue()))
				.andExpect(jsonPath("$.data.nickname").value(nickname))
				.andExpect(jsonPath("$.data.profileImageUrl").hasJsonPath())
				.andExpect(jsonPath("$.data.profileImageUrl").value(nullValue()))
				.andExpect(jsonPath("$.data.region.regionId").value(14))
				.andExpect(jsonPath("$.data.region.sido").value("서울"))
				.andExpect(jsonPath("$.data.region.sigungu").value("마포구"))
				.andExpect(jsonPath("$.data.joinedAt").value(createdAt))
				.andExpect(jsonPath("$.data.phone").doesNotHaveJsonPath())
				.andExpect(jsonPath("$.data.clothesCount").value(0))
				.andExpect(jsonPath("$.data.inProgressRentalCount").value(0))
				.andExpect(jsonPath("$.data.completedRentalCount").value(0));

		// 공개 프로필 조회는 경로에서 선택한 회원 ID로 수행한다.
		verify(profileService).getUserProfile(targetId);
	}

	@Test
	@DisplayName("회원 ID가 숫자가 아니면 400 GLOBAL_400_3을 반환한다")
	void rejectsANonNumericUserId() throws Exception {
		mvc.perform(get(PATH, "abc").header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GLOBAL_400_3"));
	}

	@Test
	@DisplayName("회원이 없거나 프로필이 미완성이면 같은 404 USER_404_1을 반환한다")
	void returnsTheSameNotFoundForInvisibleTargets() throws Exception {
		Long incompleteId = saveMember("public-profile-incomplete", TARGET_NICKNAME, null);
		for (long userId : new long[] {Long.MAX_VALUE, incompleteId}) {
			mvc.perform(get(PATH, userId).header(HttpHeaders.AUTHORIZATION, authorization))
					.andExpect(status().isNotFound())
					.andExpect(jsonPath("$.code").value("USER_404_1"))
					.andExpect(jsonPath("$.message").value("회원을 찾을 수 없습니다."));
		}
	}

	@Test
	@DisplayName("닉네임 확인 경로는 기존대로 닉네임 사용 가능 여부를 반환한다")
	void keepsTheNicknameAvailabilityRoute() throws Exception {
		mvc.perform(get("/api/v1/users/nickname/availability").param("nickname", REQUESTER_NICKNAME))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.available").value(false));
	}

	@Test
	@DisplayName("회원 옷 목록 경로는 기존대로 옷 목록을 반환한다")
	void keepsTheUserClothesRoute() throws Exception {
		mvc.perform(get("/api/v1/users/{userId}/clothes", requesterId).header(HttpHeaders.AUTHORIZATION, authorization))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.content").isEmpty());
	}

	private Long saveMember(String kakaoId, String nickname, String phone) {
		// 새로 저장한 회원의 기본 지역이 다음 조회에서 로드되도록 컨텍스트를 비운다.
		Long userId = users.saveAndFlush(User.builder().kakaoId(kakaoId).nickname(nickname).phone(phone).build()).getId();
		em.clear();
		return userId;
	}

}
