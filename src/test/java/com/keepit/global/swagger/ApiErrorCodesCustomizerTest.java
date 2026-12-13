package com.keepit.global.swagger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.exception.ImageErrorCode;
import com.keepit.user.exception.UserErrorCode;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

class ApiErrorCodesCustomizerTest {

	private final ApiErrorCodesCustomizer customizer = new ApiErrorCodesCustomizer();

	@Test
	void keepsResponsesOnMethodsWithoutErrorCodes() throws Exception {
		// 어노테이션을 도입하지 않은 API는 기존 응답과 콘텐츠를 그대로 사용한다.
		var content = new Content().addMediaType("text/plain", new MediaType());
		var existing = new ApiResponse().description("기존 오류").content(content);
		var responses = new ApiResponses().addApiResponse("400", existing);
		var operation = new Operation().responses(responses);

		assertThat(customizer.customize(operation, handler("withoutErrorCodes"))).isSameAs(operation);
		assertThat(operation.getResponses()).isSameAs(responses).containsOnlyKeys("400");
		assertThat(responses.get("400")).isSameAs(existing);
		assertThat(existing.getContent()).isSameAs(content);
	}

	@Test
	void groupsCodesFromInterfaceByAscendingStatusAndKeepsDeclarationOrder() throws Exception {
		// 기존 상태 순서와 선언 순서를 섞어도 생성된 응답은 상태 오름차순이어야 한다.
		var responses = new ApiResponses()
				.addApiResponse("500", new ApiResponse())
				.addApiResponse("400", new ApiResponse().description(" "));
		var operation = new Operation().responses(responses);

		var result = customizer.customize(operation, handler("withErrorCodes")).getResponses();

		assertThat(result.keySet()).containsExactly("400", "401", "500");
		assertThat(result.get("400").getContent().get("application/json").getExamples().keySet())
				.containsExactly("AUTH_400_3", "AUTH_400_2", "IMAGE_400_2", "GLOBAL_400_3");
		assertThat(result.get("400").getDescription()).isEqualTo("AUTH_400_3, AUTH_400_2, IMAGE_400_2, GLOBAL_400_3");
		assertThat(result.get("401").getContent().get("application/json").getExamples()).containsOnlyKeys("AUTH_401_2");
		assertThat(result.get("500").getContent().get("application/json").getExamples()).containsOnlyKeys("IMAGE_500_1");
	}

	@Test
	void documentsUserCodesAsNotFoundErrorExamples() throws Exception {
		// 문서 인터페이스의 회원 오류 선언도 공통 404 예시로 만드는지 확인한다.
		var responses = customizer.customize(new Operation(), handler("withUserErrorCode")).getResponses();
		assertThat(responses).containsOnlyKeys("404");
		var mediaType = responses.get("404").getContent().get("application/json");
		assertThat(mediaType.getSchema().get$ref()).isEqualTo("#/components/schemas/ErrorResponse");
		assertThat(mediaType.getExamples()).containsOnlyKeys("USER_404_1");

		var value = Json.mapper().valueToTree(mediaType.getExamples().get("USER_404_1").getValue());
		assertThat(value.path("success").asBoolean()).isFalse();
		assertThat(value.path("code").asText()).isEqualTo("USER_404_1");
		assertThat(value.path("httpStatus").asInt()).isEqualTo(404);
		assertThat(value.path("message").asText()).isEqualTo("회원을 찾을 수 없습니다.");
		assertThat(value.path("data").isNull()).isTrue();
	}

	@Test
	void prefixesEnumMessageWithCodeWhenNoSummaryIsDeclared() throws Exception {
		// 별도 요약이 없는 API도 코드로 찾을 수 있고 응답 메시지를 안내로 사용한다.
		var result = customizer.customize(new Operation(), handler("withErrorCodes")).getResponses();
		var example = result.get("400").getContent().get("application/json").getExamples().get("AUTH_400_3");

		assertThat(example.getSummary()).isEqualTo("AUTH_400_3 · " + AuthErrorCode.INVALID_PHONE.getMessage());
	}

	@Test
	void prefixesDetailSummaryWithCode() throws Exception {
		// API가 지정한 짧은 상황 이름을 코드와 함께 표시한다.
		var result = customizer.customize(new Operation(), handler("withErrorCodes")).getResponses();
		var example = result.get("400").getContent().get("application/json").getExamples().get("AUTH_400_2");

		assertThat(example.getSummary()).isEqualTo("AUTH_400_2 · 닉네임 입력 오류");
	}

	@Test
	void appliesDetailDescriptionToMatchingExample() throws Exception {
		// 화면 안내는 지정한 코드의 예시에만 붙는다.
		var result = customizer.customize(new Operation(), handler("withErrorCodes")).getResponses();
		var examples = result.get("400").getContent().get("application/json").getExamples();

		assertThat(examples.get("AUTH_400_2").getDescription()).isEqualTo("닉네임을 고쳐 다시 제출한다.");
		assertThat(examples.get("AUTH_400_3").getDescription()).isNull();
	}

	@Test
	void rejectsDetailsForUndeclaredCodes() throws Exception {
		// 코드 선언이 비어 있어도 잘못 붙인 설명을 무시하지 않는다.
		var handlerMethod = handler("withUndeclaredDetail");
		assertThatThrownBy(() -> customizer.customize(new Operation(), handlerMethod))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("AUTH_400_2");
	}

	@Test
	void keepsExistingDescriptionAndReplacesContentForDocumentedStatus() throws Exception {
		// 코드 목록을 붙여도 앱에 필요한 안내와 기존 성공 응답은 유지한다.
		var success = new ApiResponse().description("성공");
		var existing = new ApiResponse().description("앱은 입력을 수정한 뒤 다시 제출한다.")
				.content(new Content().addMediaType("text/plain", new MediaType()));
		var operation = new Operation().responses(new ApiResponses().addApiResponse("200", success)
				.addApiResponse("400", existing));

		var result = customizer.customize(operation, handler("withErrorCodes")).getResponses();

		assertThat(result.get("200")).isSameAs(success);
		assertThat(result.get("400").getDescription()).isEqualTo("앱은 입력을 수정한 뒤 다시 제출한다.");
		assertThat(result.get("400").getContent()).containsOnlyKeys("application/json");
	}

	private static HandlerMethod handler(String method) throws NoSuchMethodException {
		return new HandlerMethod(new TestController(), TestController.class.getMethod(method));
	}

	private interface TestApiDocs {

		// 실제 컨트롤러와 같은 방식으로 문서 인터페이스에 에러 코드를 선언한다.
		@ApiErrorCodes(
				auth = {AuthErrorCode.INVALID_SIGNUP_TOKEN, AuthErrorCode.INVALID_PHONE, AuthErrorCode.INVALID_NICKNAME},
				image = {ImageErrorCode.IMAGE_UPLOAD_FAILED, ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT},
				global = {ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER},
				details = @ApiErrorCodes.Detail(code = "AUTH_400_2", summary = "닉네임 입력 오류",
						description = "닉네임을 고쳐 다시 제출한다."))
		void withErrorCodes();

		// 회원 오류 그룹만 선언해도 조회 오류를 문서화할 수 있다.
		@ApiErrorCodes(user = UserErrorCode.USER_NOT_FOUND)
		void withUserErrorCode();
	}

	private static class TestController implements TestApiDocs {

		@Override
		public void withErrorCodes() {}

		@Override
		public void withUserErrorCode() {}

		public void withoutErrorCodes() {}

		// 유효한 코드라도 이 API에서 선언하지 않았으면 문서 생성이 실패해야 한다.
		@ApiErrorCodes(details = @ApiErrorCodes.Detail(code = "AUTH_400_2", summary = "닉네임 입력 오류"))
		public void withUndeclaredDetail() {}
	}
}
