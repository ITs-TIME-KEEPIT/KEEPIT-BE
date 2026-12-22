package com.keepit.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.auth.controller.KakaoLoginController;
import com.keepit.auth.controller.LogoutController;
import com.keepit.auth.controller.UserDeleteController;
import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.auth.service.KakaoLoginService;
import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.config.SwaggerConfig;
import com.keepit.global.response.code.BaseResponseCode;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.exception.ImageErrorCode;
import com.keepit.user.controller.UserController;
import com.keepit.user.entity.UserDeleteReason;
import com.keepit.user.service.ProfileService;
import com.keepit.user.service.UserDeleteService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hamcrest.Matchers;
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

@WebMvcTest({KakaoLoginController.class, LogoutController.class, UserDeleteController.class, UserController.class})
@AutoConfigureMockMvc(addFilters = false)
@Import({SwaggerConfig.class, SpringDocConfiguration.class, SpringDocConfigProperties.class,
		SpringDocWebMvcConfiguration.class})
class AuthApiDocsTest {

	private static final String JSON_CONTENT = "/content/application~1json";
	private static final String DELETE_PATH = "/api/v1/auth/delete";

	@Autowired
	MockMvc mvc;
	@Autowired
	JsonMapper json;

	@MockitoBean KakaoLoginService login;
	@MockitoBean LoginTokenService loginTokens;
	@MockitoBean ProfileService profileService;
	@MockitoBean UserDeleteService userDeleteService;

	@Test
	void publicOperationsKeepTheirOwnAuthenticationExamples() throws Exception {
		// 공개·등록 경로는 일반 액세스 토큰 검사에서 발생하는 공통 오류를 추가하지 않는다.
		var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		JsonNode paths = json.readTree(response).path("paths");
		Map<String, String> publicOperations = Map.of(
				"/api/v1/auth/kakao/login", "post",
				"/api/v1/auth/kakao/refresh", "post",
				"/api/v1/users/profile", "post",
				"/api/v1/users/nickname/availability", "get");
		publicOperations.forEach((path, method) -> {
			JsonNode responses = paths.path(path).path(method).path("responses");
			assertThat(responses.path("200").isObject()).as("%s %s", method, path).isTrue();
			assertThat(responses.at("/401/content/application~1json/examples/GLOBAL_401").isMissingNode()).isTrue();
			assertThat(responses.at("/403/content/application~1json/examples/AUTH_403_2").isMissingNode()).isTrue();
		});
		// 정지 회원이 403을 받는 재발급·등록과 달리 로그인·닉네임 확인에는 정지 예시도 없다.
		assertThat(paths.path("/api/v1/auth/kakao/login")
				.at("/post/responses/403/content/application~1json/examples/AUTH_403_1").isMissingNode()).isTrue();
		assertThat(paths.path("/api/v1/users/nickname/availability")
				.at("/get/responses/403/content/application~1json/examples/AUTH_403_1").isMissingNode()).isTrue();
	}

	@Test
	void swaggerDocumentsLogoutWithAccessTokenAndErrorExamples() throws Exception {
		// 로그아웃은 KEEPIT 액세스 토큰으로 호출하며 요청 본문과 파라미터가 없다.
		String logoutPost = "$.paths['/api/v1/auth/logout'].post";
		String successExample = logoutPost + ".responses['200'].content['application/json'].examples.SUCCESS_200.value";
		var response = mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(logoutPost + ".summary").value("KEEPIT 로그아웃 (AUTH-160)"))
				.andExpect(jsonPath("$.security[0].bearerAuth").isArray())
				.andExpect(jsonPath(logoutPost + ".security.length()").value(1))
				.andExpect(jsonPath(logoutPost + ".security[0].bearerAuth").isArray())
				.andExpect(jsonPath(logoutPost + ".requestBody").doesNotExist())
				.andExpect(jsonPath(logoutPost + ".parameters").doesNotExist())
				// 성공 예시에는 별도 데이터가 없다.
				.andExpect(jsonPath(successExample + ".code").value("SUCCESS_200"))
				.andExpect(jsonPath(successExample + ".data").doesNotExist())
				.andReturn().getResponse().getContentAsByteArray();
		JsonNode operation = json.readTree(response).path("paths").path("/api/v1/auth/logout").path("post");
		assertThat(operation.at("/security/0").propertyNames()).containsExactly("bearerAuth");

		// 공통 오류 스키마와 코드별 예시, 이미 로그아웃한 세션에 대한 안내를 확인한다.
		JsonNode responses = operation.path("responses");
		assertErrorExamples(responses.path("401"), Map.of("GLOBAL_401", ErrorResponseCode.UNAUTHORIZED_REQUEST));
		assertErrorExamples(responses.path("403"), Map.of(
				"AUTH_403_1", AuthErrorCode.SUSPENDED,
				"AUTH_403_2", AuthErrorCode.PROFILE_REQUIRED));
		assertThat(responses.at("/401/content/application~1json/examples/GLOBAL_401/description").asString())
				.contains("이미 로그아웃한 세션", "새 세션은 유지된다", "로그인 화면으로 이동한다");
	}

	@Test
	@DisplayName("탈퇴 문서는 본인 인증만 요구하고 요청에는 선택 사유 두 필드만 노출한다")
	void documentsDeleteUserSecurityAndSchema() throws Exception {
		// 토큰에서 꺼내는 회원 ID와 세션 ID는 클라이언트 입력으로 노출하지 않는다.
		JsonNode document = readApiDocs();
		JsonNode operation = document.path("paths").path(DELETE_PATH).path("post");
		assertThat(operation.path("summary").asString()).isEqualTo("회원 탈퇴 (AUTH-170)");
		assertThat(operation.path("tags")).extracting(node -> node.asString()).containsExactly("Auth");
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
	void swaggerSeparatesKakaoLoginFromUserProfileRegistration() throws Exception {
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.summary").value("카카오 모바일 로그인 (AUTH-100)"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.requestBody").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.parameters").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.security.length()").value(1))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].post.security[0].kakaoBearerAuth").isArray())
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.type").value("http"))
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.scheme").value("bearer"))
				.andExpect(jsonPath("$.security[0].bearerAuth").isArray())
				// Authorize 창에서 입력할 토큰을 API별로 구분한다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.summary").value("KEEPIT JWT 토큰 재발급"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.description",
						Matchers.containsString("KEEPIT 백엔드가 발급한 JWT 리프레시 토큰")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.security.length()").value(1))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.security[0].keepitRefreshBearerAuth").isArray())
				.andExpect(jsonPath("$.components.securitySchemes.keepitRefreshBearerAuth.scheme").value("bearer"))
				// 재발급 성공 예시는 응답 스키마를 유지하면서 AUTHENTICATED만 보여 주고, 실제 응답처럼 signupToken은 생략한다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json'].schema['$ref']",
						Matchers.endsWith("SuccessResponseLoginResult")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json']"
						+ ".examples.AUTHENTICATED.value.data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['200'].content['application/json']"
						+ ".examples.AUTHENTICATED.value.data.signupToken").doesNotExist())
				// 실패 응답은 공통 에러 응답 스키마와 실제 에러 코드 예시를 보여 준다.
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['400'].content['application/json']"
						+ ".examples.AUTH_400_4.value.code").value("AUTH_400_4"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['401'].content['application/json']"
						+ ".examples.AUTH_401_3.value.code").value("AUTH_401_3"))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['403'].content['application/json']"
						+ ".examples.AUTH_403_1.value.success").value(false))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/refresh'].post.responses['403'].content['application/json'].schema['$ref']",
						Matchers.endsWith("ErrorResponse")))
				// 정해진 값만 오는 status는 값별 의미를 설명에 적는다.
				.andExpect(jsonPath("$.components.schemas.LoginResult.properties.status.description",
						Matchers.allOf(Matchers.containsString("PROFILE_REQUIRED"), Matchers.containsString("AUTHENTICATED"))))
				.andExpect(jsonPath("$.components.securitySchemes.bearerAuth.description",
						Matchers.containsString("백엔드가 발급한 KEEPIT JWT")))
				.andExpect(jsonPath("$.components.securitySchemes.kakaoBearerAuth.description",
						Matchers.containsString("POST /api/v1/auth/kakao/login 하나에만")))
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/login'].get").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/callback']").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/auth/kakao/profile']").doesNotExist())
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.summary").value("회원 프로필 등록 (AUTH-110)"))
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.tags[0]").value("Users"))
				.andExpect(jsonPath("$.paths['/api/v1/users/profile'].post.requestBody.content['multipart/form-data']").exists());
	}

	@Test
	void profileRegistrationDocumentsAuthenticatedSuccess() throws Exception {
		// 공용 로그인 스키마를 쓰면서도 등록 성공에 실제로 오는 필드만 예시에 표시하는지 확인한다.
		String content = "$.paths['/api/v1/users/profile'].post.responses['200'].content";
		String mediaType = content + "['application/json']";
		String example = mediaType + ".examples.AUTHENTICATED.value";
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(content + "['*/*']").doesNotHaveJsonPath())
				.andExpect(jsonPath(mediaType + ".schema['$ref']").value("#/components/schemas/SuccessResponseLoginResult"))
				.andExpect(jsonPath(example + ".code").value("SUCCESS_200"))
				.andExpect(jsonPath(example + ".data.status").value("AUTHENTICATED"))
				.andExpect(jsonPath(example + ".data.signupToken").doesNotHaveJsonPath());
	}

	@Test
	void nicknameAvailabilityDocumentsPublicQueryAndErrors() throws Exception {
		// 닉네임 확인의 화면 번호와 공개 API의 인증 설정을 확인한다.
		var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		var document = json.readTree(response);
		var operation = document.path("paths").path("/api/v1/users/nickname/availability").path("get");
		assertThat(operation.path("summary").asString()).isEqualTo("닉네임 중복 확인 (AUTH-110)");
		var security = operation.path("security");
		assertThat(security.isArray()).as("공개 API의 security 배열").isTrue();
		assertThat(security).isEmpty();
		assertThat(operation.path("description").asString()).contains("인증이 필요 없는", "Authorization");

		// 닉네임을 필수 문자열 쿼리 파라미터로 보내도록 안내하는지 확인한다.
		assertThat(operation.path("parameters")).anySatisfy(parameter -> {
			assertThat(parameter.path("name").asString()).isEqualTo("nickname");
			assertThat(parameter.path("in").asString()).isEqualTo("query");
			assertThat(parameter.path("required").asBoolean()).isTrue();
			assertThat(parameter.path("schema").path("type").asString()).isEqualTo("string");
		});

		// 성공 예시와 응답 스키마 모두 사용 가능 여부를 불리언으로 표시하는지 확인한다.
		var responses = operation.path("responses");
		var mediaType = responses.path("200").at("/content/application~1json");
		var available = mediaType.at("/examples/AVAILABLE/value/data/available");
		var taken = mediaType.at("/examples/TAKEN/value/data/available");
		assertThat(available.isBoolean()).isTrue();
		assertThat(available.asBoolean()).isTrue();
		assertThat(taken.isBoolean()).isTrue();
		assertThat(taken.asBoolean()).isFalse();
		String responseRef = mediaType.at("/schema/$ref").asString();
		assertThat(responseRef).startsWith("#/components/schemas/");
		var dataSchema = document.at(responseRef.substring(1)).at("/properties/data");
		String dataRef = dataSchema.path("$ref").asString();
		assertThat(dataRef).startsWith("#/components/schemas/");
		assertThat(document.at(dataRef.substring(1)).at("/properties/available/type").asString())
				.isEqualTo("boolean");

		// 앱이 닉네임 누락과 잘못된 입력을 구분할 수 있도록 오류 예시를 확인한다.
		assertErrorExamples(responses.path("400"), Map.of(
				"AUTH_400_2", AuthErrorCode.INVALID_NICKNAME,
				"GLOBAL_400_3", ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER));
	}

	@Test
	void profileRegistrationDocumentsRequiredAgreementsAndErrorExamples() throws Exception {
		// 생성된 OpenAPI 응답에서 인라인 스키마와 컴포넌트 참조를 모두 읽을 수 있게 한다.
		var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		var document = json.readTree(response);
		var operation = document.path("paths").path("/api/v1/users/profile").path("post");
		var requestBody = operation.path("requestBody");
		var schema = requestBody.path("content").path("multipart/form-data").path("schema");
		if (schema.has("$ref")) {
			schema = document.at(schema.path("$ref").asString().substring(1));
		}

		// 두 동의는 불리언 필수값이고, 사진은 선택 파일로 안내하는지 확인한다.
		assertThat(requestBody.path("required").asBoolean()).isTrue();
		assertThat(schema.path("required")).extracting(node -> node.asString())
				.containsExactlyInAnyOrder("nickname", "phone", "termsAgreed", "privacyAgreed");
		var properties = schema.path("properties");
		for (String name : Set.of("termsAgreed", "privacyAgreed")) {
			var agreement = properties.path(name);
			assertThat(agreement.path("type").asString()).isEqualTo("boolean");
			assertThat(agreement.path("example").asString()).isEqualTo("true");
		}
		assertThat(properties.path("profileImage").path("format").asString()).isEqualTo("binary");

		// 등록 폼에서도 허용하는 한글 범위와 길이, 대소문자 기준을 안내하는지 확인한다.
		assertThat(properties.at("/nickname/description").asString()).contains("가", "힣", "2~10", "대소문자");

		// 폼 필드가 쿼리에도 노출되면 클라이언트가 잘못된 위치에 값을 보낼 수 있다.
		var fields = Set.of("nickname", "phone", "termsAgreed", "privacyAgreed", "profileImage");
		assertThat(operation.path("parameters")).noneMatch(parameter ->
				"query".equals(parameter.path("in").asString()) && fields.contains(parameter.path("name").asString()));

		// 앱이 상태와 코드에 맞는 안내를 고를 수 있도록 공개된 예시 집합과 본문을 확인한다.
		assertThat(document.at("/components/schemas/ErrorResponse/properties").isObject()).isTrue();
		var responses = operation.path("responses");
		assertErrorExamples(responses.path("400"), Map.of(
				"AUTH_400_2", AuthErrorCode.INVALID_NICKNAME,
				"AUTH_400_3", AuthErrorCode.INVALID_PHONE,
				"AUTH_400_5", AuthErrorCode.REQUIRED_AGREEMENT_MISSING,
				"IMAGE_400_1", ImageErrorCode.IMAGE_FILE_REQUIRED,
				"IMAGE_400_2", ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT,
				"GLOBAL_400_3", ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER));
		assertErrorExamples(responses.path("401"), Map.of("AUTH_401_2", AuthErrorCode.INVALID_SIGNUP_TOKEN));
		assertErrorExamples(responses.path("403"), Map.of("AUTH_403_1", AuthErrorCode.SUSPENDED));
		assertErrorExamples(responses.path("409"), Map.of(
				"AUTH_409_1", AuthErrorCode.PROFILE_COMPLETED,
				"AUTH_409_2", AuthErrorCode.NICKNAME_TAKEN));
		// 중복 예시에는 현재 대소문자 기준을 안내한다.
		assertThat(responses.path("409").at("/content/application~1json/examples/AUTH_409_2/description").asString())
				.contains("대소문자").doesNotContain("악센트");
		assertErrorExamples(responses.path("500"), Map.of("IMAGE_500_1", ImageErrorCode.IMAGE_UPLOAD_FAILED));
	}

	private JsonNode readApiDocs() throws Exception {
		var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		return json.readTree(response);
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

	private void assertErrorExamples(JsonNode response, Map<String, BaseResponseCode> expected) {
		// 스키마 참조와 실제 응답의 필드 순서까지 확인해 수동 예시와의 차이를 잡는다.
		var mediaType = response.at("/content/application~1json");
		assertThat(mediaType.path("schema").path("$ref").asString()).isEqualTo("#/components/schemas/ErrorResponse");
		var examples = mediaType.path("examples");
		assertThat(examples.propertyNames()).containsExactlyInAnyOrderElementsOf(expected.keySet());
		expected.forEach((name, code) -> {
			var example = examples.path(name);
			// 드롭다운에서 코드로 찾고 상황에 맞는 안내를 읽을 수 있어야 한다.
			assertThat(example.path("summary").asString()).startsWith(name + " · ");
			assertThat(example.path("description").asString()).as("%s 예시 설명", name).isNotBlank();
			var value = example.path("value");
			assertThat(List.copyOf(value.propertyNames()))
					.containsExactly("success", "timestamp", "code", "httpStatus", "message", "data");
			assertThat(value.path("success").isBoolean()).isTrue();
			assertThat(value.path("success").asBoolean()).isFalse();
			assertThat(value.path("timestamp").asString()).isEqualTo("2026-12-10 14:30:00");
			assertThat(value.path("code").asString()).isEqualTo(code.getCode());
			assertThat(value.path("message").asString()).isEqualTo(code.getMessage());
			assertThat(value.path("httpStatus").asInt()).isEqualTo(code.getHttpStatus().value());
			assertThat(value.path("data").isNull()).isTrue();
		});
	}
}
