package com.keepit.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.global.config.SwaggerConfig;
import com.keepit.user.controller.UserController;
import com.keepit.user.entity.UserDeleteReason;
import com.keepit.user.service.ProfileService;
import com.keepit.user.service.UserDeleteService;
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
	private static final String DELETE_PATH = "/api/v1/users/me/delete";

	@Autowired MockMvc mvc;
	@Autowired JsonMapper json;
	@MockitoBean ProfileService profileService;
	@MockitoBean UserDeleteService userDeleteService;

	@Test
	@DisplayName("내 프로필 문서는 전화번호·집계 기준과 인증 오류 예시를 제공한다")
	void documentsMyProfileResponseAndErrors() throws Exception {
		// 실제 OpenAPI에서 성공 예시와 이 경로에서 사용하는 응답 스키마를 확인한다.
		JsonNode document = readApiDocs();
		JsonNode responses = document.path("paths").path("/api/v1/users/me").at("/get/responses");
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
		// PATCH 설명은 생략된 항목을 유지하고 빈 문자열을 검증하는 규칙을 안내한다.
		JsonNode document = readApiDocs();
		JsonNode profilePath = document.path("paths").path("/api/v1/users/me");
		JsonNode patch = profilePath.path("patch");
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
	@DisplayName("탈퇴 문서는 본인 인증만 요구하고 요청에는 선택 사유 두 필드만 노출한다")
	void documentsDeleteUserSecurityAndSchema() throws Exception {
		// 토큰에서 꺼내는 회원 ID와 세션 ID는 클라이언트 입력으로 노출하지 않는다.
		JsonNode document = readApiDocs();
		JsonNode operation = document.path("paths").path(DELETE_PATH).path("post");
		assertThat(operation.path("summary").asString()).isEqualTo("회원 탈퇴");
		assertThat(operation.path("security").size()).isOne();
		assertThat(operation.at("/security/0").propertyNames()).containsExactly("bearerAuth");
		assertThat(operation.at("/security/0/bearerAuth").isArray()).isTrue();
		assertThat(operation.path("parameters").size()).isZero();
		assertThat(operation.path("description").asString()).contains("카카오 연결", "거래 기록", "새 회원 ID");

		// JSON 본문은 필수이지만 사유를 고르지 않아도 된다.
		JsonNode body = operation.path("requestBody");
		assertThat(body.path("required").asBoolean()).isTrue();
		String ref = body.at(JSON_CONTENT + "/schema/$ref").asString();
		assertThat(ref).isEqualTo("#/components/schemas/UserDeleteRequest");
		JsonNode schema = document.at(ref.substring(1));
		assertThat(schema.path("description").asString()).contains("회원과 연결하지 않고");
		assertThat(schema.path("required").size()).isZero();
		JsonNode properties = schema.path("properties");
		assertThat(properties.propertyNames()).containsExactlyInAnyOrder("reasonCode", "reasonDetail");

		// 문자열 코드와 앱 표시 문구가 실제 사유 목록과 일치하는지 확인한다.
		JsonNode code = properties.path("reasonCode");
		assertThat(code.path("type").asString()).isEqualTo("string");
		assertThat(code.path("enum")).extracting(node -> node.asString()).containsExactlyInAnyOrder(
				"NO_DESIRED_CLOTHES", "RENTAL_PROCESS_DIFFICULT", "USING_ANOTHER_SERVICE", "ETC");
		for (UserDeleteReason reason : UserDeleteReason.values()) {
			assertThat(code.path("description").asString()).contains(reason.name(), reason.getLabel());
		}
		JsonNode detail = properties.path("reasonDetail");
		assertThat(detail.path("type").asString()).isEqualTo("string");
		assertThat(detail.path("maxLength").asInt()).isEqualTo(500);
		assertThat(detail.path("description").asString()).contains("reasonCode", "ETC", "일 때만 저장", "무시");
	}

	@Test
	@DisplayName("탈퇴 요청 예시는 직접 입력과 코드만 보낸 경우, 사유 없는 빈 JSON 객체를 구분한다")
	void documentsDeleteUserRequestExamples() throws Exception {
		// 실제 요청 예시는 문자열이 아닌 JSON 객체여야 한다.
		JsonNode operation = readApiDocs().path("paths").path(DELETE_PATH).path("post");
		JsonNode examples = operation.at("/requestBody" + JSON_CONTENT + "/examples");
		assertThat(examples.propertyNames()).containsExactlyInAnyOrder("ETC", "CODE_ONLY", "NO_REASON");
		JsonNode etc = examples.at("/ETC/value");
		assertThat(etc.propertyNames()).containsExactlyInAnyOrder("reasonCode", "reasonDetail");
		assertThat(etc.path("reasonCode").asString()).isEqualTo("ETC");
		assertThat(etc.path("reasonDetail").asString()).isNotBlank();
		JsonNode codeOnly = examples.at("/CODE_ONLY/value");
		assertThat(codeOnly.propertyNames()).containsExactly("reasonCode");
		assertThat(codeOnly.path("reasonCode").asString()).isEqualTo("NO_DESIRED_CLOTHES");

		// 빈 객체가 예시 직렬화 과정에서 사라지거나 null로 바뀌지 않아야 한다.
		JsonNode noReason = examples.at("/NO_REASON/value");
		assertThat(noReason.isObject()).isTrue();
		assertThat(noReason.size()).isZero();
	}

	@Test
	@DisplayName("탈퇴 문서는 캐시 금지 헤더와 data가 null인 성공 예시, 상태별 오류를 제공한다")
	void documentsDeleteUserResponses() throws Exception {
		// data 키가 누락된 경우와 명시적인 JSON null을 구별한다.
		JsonNode responses = readApiDocs().path("paths").path(DELETE_PATH).at("/post/responses");
		JsonNode success = responses.path("200");
		assertThat(success.at("/headers/Cache-Control/schema/example").asString()).isEqualTo("no-store");
		JsonNode example = success.at(JSON_CONTENT + "/examples/SUCCESS_200/value");
		assertThat(example.path("success").asBoolean()).isTrue();
		assertThat(example.path("code").asString()).isEqualTo("SUCCESS_200");
		assertThat(example.path("httpStatus").asInt()).isEqualTo(200);
		assertThat(example.path("data").isNull()).isTrue();

		// 탈퇴 전용 오류와 자동으로 추가되는 인증 오류를 함께 검사한다.
		assertErrorExamples(responses, 400, "USER_400_2", "GLOBAL_400_2");
		assertErrorExamples(responses, 401, "GLOBAL_401");
		assertErrorExamples(responses, 403, "AUTH_403_1", "AUTH_403_2");
		assertErrorExamples(responses, 409, "USER_409_1", "USER_409_2");
		assertErrorExamples(responses, 502, "USER_502_1");
		assertThat(responses.at("/502" + JSON_CONTENT + "/examples/USER_502_1/description").asString())
				.contains("로그인 상태를 유지", "다시 요청");
	}

	@Test
	@DisplayName("회원 프로필 문서는 활동 요약과 오류 예시를 제공하고 전화번호를 제외한다")
	void documentsPublicProfileResponseAndErrors() throws Exception {
		// 성공 예시와 스키마 모두 가입 시각과 세 집계 필드를 포함하고 전화번호는 노출하지 않는다.
		JsonNode document = readApiDocs();
		JsonNode responses = document.path("paths").path("/api/v1/users/{userId}").at("/get/responses");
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
