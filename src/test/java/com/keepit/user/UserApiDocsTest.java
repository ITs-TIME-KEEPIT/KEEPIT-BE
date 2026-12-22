package com.keepit.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.global.config.SwaggerConfig;
import com.keepit.user.controller.UserController;
import com.keepit.user.service.ProfileService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@WebMvcTest(UserController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({SwaggerConfig.class, SpringDocConfiguration.class, SpringDocConfigProperties.class,
		SpringDocWebMvcConfiguration.class})
class UserApiDocsTest {

	private static final String JSON_CONTENT = "/content/application~1json";

	@Autowired MockMvc mvc;
	@Autowired JsonMapper json;
	@MockitoBean ProfileService profileService;

	@Test
	@DisplayName("내 프로필 문서는 전화번호·집계 기준과 인증 오류 예시를 제공한다")
	void documentsMyProfileResponseAndErrors() throws Exception {
		// 별도 화면 번호가 없는 조회 제목과 성공 예시, 응답 스키마를 확인한다.
		JsonNode document = readApiDocs();
		JsonNode operation = document.path("paths").path("/api/v1/users/me").path("get");
		assertThat(operation.path("summary").asString()).isEqualTo("내 프로필 조회");
		JsonNode responses = operation.path("responses");
		JsonNode success = responses.path("200").at(JSON_CONTENT);
		JsonNode example = success.at("/examples/MY_PROFILE/value");
		assertThat(example.path("code").asString()).isEqualTo("SUCCESS_200");
		assertThat(example.at("/data/phone").isString()).isTrue();
		assertThat(example.at("/data/profileImageUrl").isNull()).isTrue();
		assertThat(example.at("/data/region/regionId").asInt()).isEqualTo(14);

		// 내 프로필은 전화번호와 진행 중 집계 기준을 설명하며 가입 시각은 표시하지 않는다.
		JsonNode properties = profileProperties(document, success, "MyProfileResponse");
		assertThat(properties.path("phone").path("type").asString()).isEqualTo("string");
		assertThat(properties.has("joinedAt")).isFalse();
		assertThat(properties.at("/phone/description").asString()).contains("그대로", "마스킹");
		assertThat(properties.at("/inProgressRentalCount/description").asString())
				.contains("ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED");

		// 조회 대상 오류 대신 인증과 요청자 상태에 해당하는 오류를 안내한다.
		assertErrorExamples(responses, 401, "GLOBAL_401");
		assertErrorExamples(responses, 403, "AUTH_403_1", "AUTH_403_2");
		assertThat(responses.path("404").at(JSON_CONTENT + "/examples/USER_404_1").isMissingNode()).isTrue();
	}

	@Test
	@DisplayName("내 프로필 수정 문서는 선택 입력과 사진 첨부 예시, 조회와 같은 응답 및 오류를 제공한다")
	void documentsMyProfileUpdateRequestAndResponses() throws Exception {
		// MYP 표기와 생략된 항목·빈 문자열을 처리하는 규칙을 확인한다.
		JsonNode document = readApiDocs();
		JsonNode profilePath = document.path("paths").path("/api/v1/users/me");
		JsonNode patch = profilePath.path("patch");
		assertThat(patch.path("summary").asString()).isEqualTo("내 프로필 수정 (MYP)");
		assertThat(patch.path("description").asString()).contains("생략", "기존 값", "빈 문자열");

		// multipart 스키마에는 선택 속성 세 개가 있고 사진은 바이너리 파일로 표시된다.
		JsonNode multipart = patch.at("/requestBody/content/multipart~1form-data");
		String formRef = multipart.at("/schema/$ref").asString();
		assertThat(formRef).isEqualTo("#/components/schemas/ProfileUpdateForm");
		JsonNode form = document.at(formRef.substring(1));
		assertThat(form.path("required").size()).isZero();
		JsonNode properties = form.path("properties");
		assertThat(properties.propertyNames()).containsExactlyInAnyOrder("nickname", "phone", "profileImage");
		assertThat(properties.at("/profileImage/type").asString()).isEqualTo("string");
		assertThat(properties.at("/profileImage/format").asString()).isEqualTo("binary");

		// 각 요청 예시에는 변경하는 항목 하나만 포함된다.
		JsonNode requestExamples = multipart.path("examples");
		assertThat(requestExamples.propertyNames()).containsExactlyInAnyOrder("NICKNAME_ONLY", "PHOTO_ONLY");
		JsonNode nicknameExample = requestExamples.at("/NICKNAME_ONLY/value");
		assertThat(nicknameExample.propertyNames()).containsExactly("nickname");
		assertThat(nicknameExample.path("nickname").asString()).isEqualTo("새별");
		JsonNode photoExample = requestExamples.at("/PHOTO_ONLY/value");
		assertThat(photoExample.propertyNames()).containsExactly("profileImage");
		assertThat(photoExample.path("profileImage").asString()).isEqualTo("profile.png");

		// 성공 응답은 GET과 같은 스키마를 참조하고 예시의 data도 그 속성만 담는다.
		JsonNode responses = patch.path("responses");
		JsonNode success = responses.path("200").at(JSON_CONTENT);
		JsonNode getSuccess = profilePath.at("/get/responses/200" + JSON_CONTENT);
		assertThat(success.at("/schema/$ref").asString()).isEqualTo(getSuccess.at("/schema/$ref").asString());
		JsonNode successExample = success.at("/examples/UPDATED_MY_PROFILE/value");
		assertThat(successExample.path("code").asString()).isEqualTo("SUCCESS_200");
		assertThat(successExample.path("data").propertyNames()).containsExactlyInAnyOrderElementsOf(
				profileProperties(document, success, "MyProfileResponse").propertyNames());

		// 상태별 실제 오류 코드가 공통 오류 응답 형식으로 제공된다.
		assertErrorExamples(responses, 400, "AUTH_400_2", "AUTH_400_3", "USER_400_1", "IMAGE_400_1", "IMAGE_400_2");
		assertErrorExamples(responses, 401, "GLOBAL_401");
		assertErrorExamples(responses, 403, "AUTH_403_1", "AUTH_403_2");
		assertErrorExamples(responses, 409, "AUTH_409_2");
	}

	@Test
	@DisplayName("회원 프로필 문서는 활동 요약과 오류 예시를 제공하고 전화번호를 제외한다")
	void documentsPublicProfileResponseAndErrors() throws Exception {
		// 다른 회원의 프로필 화면 번호와 공개 응답 필드를 확인한다.
		JsonNode document = readApiDocs();
		JsonNode operation = document.path("paths").path("/api/v1/users/{userId}").path("get");
		assertThat(operation.path("summary").asString()).isEqualTo("회원 프로필 조회 (BRW-220)");
		JsonNode responses = operation.path("responses");
		JsonNode success = responses.path("200").at(JSON_CONTENT);
		JsonNode example = success.at("/examples/USER_PROFILE/value");
		assertThat(example.path("code").asString()).isEqualTo("SUCCESS_200");
		assertThat(example.at("/data/profileImageUrl").asString()).isEqualTo("/local-images/profiles/42.jpg");
		assertThat(example.at("/data/joinedAt").asString()).isEqualTo("2026-10-08T14:30:00");
		String[] publicFields = {"userId", "nickname", "profileImageUrl", "region", "joinedAt", "clothesCount",
				"inProgressRentalCount", "completedRentalCount"};
		assertThat(example.path("data").propertyNames()).containsExactlyInAnyOrder(publicFields);
		assertThat(profileProperties(document, success, "UserProfileResponse").propertyNames())
				.containsExactlyInAnyOrder(publicFields);

		// 오류 상태마다 대응하는 코드가 공통 오류 응답의 예시로 공개되어야 한다.
		assertErrorExamples(responses, 400, "GLOBAL_400_3");
		assertErrorExamples(responses, 401, "GLOBAL_401");
		assertErrorExamples(responses, 403, "AUTH_403_1", "AUTH_403_2");
		assertErrorExamples(responses, 404, "USER_404_1");
	}

	private JsonNode readApiDocs() throws Exception {
		var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		return json.readTree(response);
	}

	private static JsonNode profileProperties(JsonNode document, JsonNode success, String schemaName) {
		// 성공 응답의 data 참조가 다른 프로필 스키마로 연결되지 않는지 확인한다.
		String wrapperRef = success.at("/schema/$ref").asString();
		assertThat(wrapperRef).isEqualTo("#/components/schemas/SuccessResponse" + schemaName);
		String profileRef = document.at(wrapperRef.substring(1)).at("/properties/data/$ref").asString();
		assertThat(profileRef).isEqualTo("#/components/schemas/" + schemaName);
		return document.at(profileRef.substring(1)).path("properties");
	}

	private static void assertErrorExamples(JsonNode responses, int statusCode, String... codes) {
		// 상태별 예시 이름과 본문의 코드가 모두 실제 오류와 일치해야 한다.
		JsonNode content = responses.path(Integer.toString(statusCode)).at(JSON_CONTENT);
		assertThat(content.at("/schema/$ref").asString()).isEqualTo("#/components/schemas/ErrorResponse");
		JsonNode examples = content.path("examples");
		assertThat(examples.propertyNames()).containsExactlyInAnyOrder(codes);
		for (String code : codes) {
			JsonNode value = examples.path(code).path("value");
			assertThat(value.path("code").asString()).isEqualTo(code);
			assertThat(value.path("httpStatus").asInt()).isEqualTo(statusCode);
		}
	}

}
