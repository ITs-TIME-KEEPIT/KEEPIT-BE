package com.keepit.global.oauth.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.keepit.global.oauth.kakao.dto.KakaoTokenInfo;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@ExtendWith(OutputCaptureExtension.class)
class KakaoOAuthClientTest {

	private static final long KAKAO_ID = 12345678901L;
	private static final String ADMIN_KEY = "test-only-kakao-admin-key";
	private static final String UNLINK_URI = "https://kapi.kakao.com/v1/user/unlink";
	private static final String SUCCESS_BODY = "{\"id\":12345678901}";

	private MockRestServiceServer server;
	private RestClient restClient;
	private KakaoOAuthClient client;

	@BeforeEach
	void setUp() {
		// 실서버로 요청이 나가지 않도록 두 API 모두 같은 모의 서버에 연결한다.
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		restClient = builder.build();
		client = new KakaoOAuthClient(restClient, new KakaoProperties(1659627L, ADMIN_KEY));
	}

	@AfterEach
	void keepsCredentialsAndPayloadsOutOfLogs(CapturedOutput output) {
		// 성공·실패·재시도 모두 인증 정보, 회원번호, 요청 폼과 응답 원문을 로그에 남기지 않는다.
		assertThat(output.getAll()).doesNotContain(ADMIN_KEY, "sdk-access-token", "Authorization", "KakaoAK ",
				"12345678901", "12345678902", "target_id", "private-kakao-message");
	}

	@Test
	void readsIdentityAppIdAndLifetimeFromKakao() {
		// 어드민 키가 설정돼 있어도 토큰 조회에는 사용자 토큰만 한 번 보낸다.
		server.expect(once(), requestTo("https://kapi.kakao.com/v1/user/access_token_info"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(request -> {
					assertThat(request.getHeaders().get(HttpHeaders.AUTHORIZATION))
							.containsExactly("Bearer sdk-access-token");
					request.getHeaders().forEach((name, values) ->
							assertThat(values).noneMatch(value -> value.contains(ADMIN_KEY)));
				})
				.andExpect(content().string(""))
				.andRespond(withSuccess("""
						{"id":12345678901,"app_id":1659627,"expires_in":3599}
						""", MediaType.APPLICATION_JSON));

		assertThat(client.getTokenInfo("sdk-access-token"))
				.isEqualTo(new KakaoTokenInfo(12345678901L, 1659627L, 3599L));
		server.verify();
	}

	@Test
	@DisplayName("어드민 키와 32비트를 넘는 회원번호를 폼으로 전송하고 같은 번호가 돌아오면 연결을 끊는다")
	void unlinksMatchingKakaoId() {
		// 요청한 회원과 응답의 회원이 같을 때 연결 해제가 한 번에 끝나는지 확인한다.
		expectUnlink(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

		assertThat(client.unlink(KAKAO_ID)).isEqualTo(KakaoUnlinkResult.UNLINKED);
		server.verify();
	}

	@ParameterizedTest(name = "잘못된 성공 응답 [{0}]")
	@ValueSource(strings = {"", "{}", "{\"id\":null}", "{\"id\":12345678902}", "{\"id\":", "{\"code\":-101}"})
	void rejectsInvalidSuccessBodyWithoutRetry(String body) {
		// 응답에서 요청한 회원번호를 확인할 수 없으면 재전송하지 않는다.
		expectUnlink(withSuccess(body, MediaType.APPLICATION_JSON));
		assertUnlinkFails(client);
	}

	@Test
	@DisplayName("HTTP 400의 숫자 코드 -101은 메시지와 무관하게 이미 해제된 연결로 처리한다")
	void acceptsAlreadyUnlinkedWithoutRetry() {
		// 이미 연결이 끊겼다는 응답은 성공으로 처리하므로 추가 요청을 허용하지 않는다.
		expectUnlink(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
				.body("{\"code\":-101,\"msg\":\"private-kakao-message\"}"));

		assertThat(client.unlink(KAKAO_ID)).isEqualTo(KakaoUnlinkResult.ALREADY_UNLINKED);
		server.verify();
	}

	@ParameterizedTest(name = "HTTP {0} 오류 [{1}]")
	@MethodSource("unlinkErrors")
	void rejectsOtherHttpErrorsWithoutRetry(HttpStatus status, String body) {
		// 오류 응답을 받은 경우에는 카카오에 요청이 도달했으므로 다시 보내지 않는다.
		expectUnlink(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
		assertUnlinkFails(client);
	}

	private static Stream<Arguments> unlinkErrors() {
		// 메시지에만 -101이 있거나 숫자 코드가 아닌 경우, HTTP 상태가 다른 경우를 구분한다.
		return Stream.of(
				Arguments.of(HttpStatus.BAD_REQUEST, "{\"code\":-1,\"msg\":\"private-kakao-message\"}"),
				Arguments.of(HttpStatus.BAD_REQUEST, "{\"msg\":\"-101\"}"),
				Arguments.of(HttpStatus.BAD_REQUEST, "{\"code\":\"-101\"}"),
				Arguments.of(HttpStatus.BAD_REQUEST, "{\"code\":"),
				Arguments.of(HttpStatus.BAD_REQUEST, ""),
				Arguments.of(HttpStatus.UNAUTHORIZED, "{\"code\":-101}"),
				Arguments.of(HttpStatus.FORBIDDEN, "{\"code\":-101}"),
				Arguments.of(HttpStatus.TOO_MANY_REQUESTS, "{\"code\":-101}"),
				Arguments.of(HttpStatus.INTERNAL_SERVER_ERROR, "{\"code\":-101,\"msg\":\"private-kakao-message\"}"));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = "   ")
	void rejectsMissingAdminKeyBeforeSending(String adminKey) {
		// 기대 요청을 등록하지 않아 키가 없을 때 한 번이라도 전송하면 모의 서버가 실패한다.
		var withoutKey = new KakaoOAuthClient(restClient, new KakaoProperties(1659627L, adminKey));
		assertUnlinkFails(withoutKey);
	}

	@ParameterizedTest(name = "{0} 이후 두 번째 요청 성공")
	@MethodSource("connectionFailures")
	void retriesConnectionFailureOnceAndReturnsSuccess(IOException failure) {
		// 첫 시도는 연결 전에 실패하고 동일한 두 번째 요청만 카카오 응답을 받는다.
		expectUnlink(request -> { throw failure; });
		expectUnlink(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

		assertThat(client.unlink(KAKAO_ID)).isEqualTo(KakaoUnlinkResult.UNLINKED);
		server.verify();
	}

	@ParameterizedTest(name = "{0} 연속 발생 시 두 번만 요청")
	@MethodSource("connectionFailures")
	void stopsAfterSecondConnectionFailure(IOException failure) {
		// 두 번째도 연결되지 않으면 세 번째 요청 없이 실패를 전달한다.
		expectUnlink(request -> { throw failure; });
		expectUnlink(request -> { throw failure; });
		assertUnlinkFails(client);
	}

	private static Stream<IOException> connectionFailures() {
		return Stream.of(new ConnectException("Connection refused"), new UnknownHostException("kapi.kakao.com"));
	}

	@ParameterizedTest(name = "{0} 발생 시 한 번만 요청")
	@MethodSource("nonRetryableFailures")
	void doesNotRetryTimeoutOrOtherIoFailure(IOException failure) {
		// 연결·읽기 시간 초과와 연결 중단은 요청이 도달하지 않았다고 단정할 수 없다.
		expectUnlink(request -> { throw failure; });
		assertUnlinkFails(client);
	}

	private static Stream<IOException> nonRetryableFailures() {
		return Stream.of(new SocketTimeoutException("Connect timed out"), new SocketTimeoutException("Read timed out"),
				new SocketException("Connection reset"));
	}

	private void expectUnlink(ResponseCreator response) {
		// 폼 필드 순서와 무관하게 회원번호가 잘리지 않고 두 필드만 보내지는지 검사한다.
		var form = new LinkedMultiValueMap<String, String>();
		form.add("target_id_type", "user_id");
		form.add("target_id", "12345678901");

		// 각 시도에 한 번씩만 응답을 등록해 재시도 횟수와 인증 헤더까지 확인한다.
		server.expect(once(), requestTo(UNLINK_URI))
				.andExpect(method(HttpMethod.POST))
				.andExpect(request -> assertThat(request.getHeaders().get(HttpHeaders.AUTHORIZATION))
						.containsExactly("KakaoAK " + ADMIN_KEY))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
				.andExpect(content().formData(form))
				.andRespond(response);
	}

	private void assertUnlinkFails(KakaoOAuthClient target) {
		// 구현 누락이나 모의 서버의 요청 불일치가 통신 실패로 통과하지 않게 한다.
		assertThatThrownBy(() -> target.unlink(KAKAO_ID)).isInstanceOf(RestClientException.class);
		server.verify();
	}
}
