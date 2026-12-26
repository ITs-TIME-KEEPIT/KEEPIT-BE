package com.keepit.global.firebase;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.firebase.FirebaseApp;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
@ResourceLock("firebase-apps")
class FirebaseInitializerTest {

	private static final String SERVICE_ACCOUNT_PROPERTY = "firebase.service-account=";
	private static final String SERVICE_ACCOUNT_FILE_PROPERTY = "firebase.service-account-file=";
	private static final String SETTINGS_ERROR = "Firebase 서비스 계정 설정 오류";

	// 외부 환경변수의 키가 테스트에 섞이지 않도록 두 설정을 비운다.
	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withPropertyValues(SERVICE_ACCOUNT_PROPERTY, SERVICE_ACCOUNT_FILE_PROPERTY)
			.withUserConfiguration(FirebaseInitializer.class);

	@TempDir
	Path tempDirectory;
	private List<FirebaseApp> originalApps;

	@BeforeEach
	void rememberExistingApps() {
		// 기본 앱은 JVM 전역이므로 이 테스트가 독립된 상태에서 시작하는지 확인한다.
		originalApps = FirebaseApp.getApps();
		assertThat(originalApps).isEmpty();
	}

	@AfterEach
	void deleteTestAppsOnFailure() {
		// 중간 단언 실패로 이후 테스트에 앱이 남지 않도록 이 테스트에서 생성된 앱만 정리한다.
		for (FirebaseApp app : FirebaseApp.getApps()) {
			if (originalApps.stream().noneMatch(original -> original == app)) {
				app.delete();
			}
		}
	}

	@Test
	@DisplayName("서비스 계정 JSON과 파일 위치가 모두 비면 기본 앱을 만들지 않는다")
	void skipsInitializationWhenBothSettingsAreEmpty() {
		// 두 설정이 빈 상태에서도 컨텍스트가 정상적으로 기동하는지 확인한다.
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(FirebaseApp.getApps()).isEmpty();
		});
	}

	@Test
	@DisplayName("서비스 계정 JSON 문자열로 기본 앱을 만들고 컨텍스트 종료 시 삭제한다")
	void createsAndDeletesDefaultAppFromJson() throws GeneralSecurityException {
		// 파일 없이 JSON 문자열만으로 SDK에 기본 앱이 등록되는지 확인한다.
		runner.withPropertyValues(SERVICE_ACCOUNT_PROPERTY + serviceAccountJson()).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(FirebaseApp.getApps()).containsExactly(FirebaseApp.getInstance());
		});

		// 정리 훅이 실행되기 전에 컨텍스트가 앱을 삭제했는지 확인한다.
		assertThat(FirebaseApp.getApps()).isEmpty();
	}

	@Test
	@DisplayName("서비스 계정 JSON이 정상이면 파일이 없어도 기본 앱을 만든다")
	void prefersJsonOverMissingFile() throws GeneralSecurityException {
		// 파일을 먼저 읽으면 기동에 실패하도록 존재하지 않는 경로를 지정한다.
		Path missingFile = tempDirectory.resolve("missing.json");
		runner.withPropertyValues(SERVICE_ACCOUNT_PROPERTY + serviceAccountJson(),
				SERVICE_ACCOUNT_FILE_PROPERTY + missingFile.toUri().toASCIIString()).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(FirebaseApp.getApps()).containsExactly(FirebaseApp.getInstance());
		});
	}

	@Test
	@DisplayName("JSON 문자열이 깨지면 정상 파일로 대체하지 않고 원문 노출 없이 기동을 중단한다")
	void rejectsMalformedJsonDespiteValidFile(CapturedOutput output) throws GeneralSecurityException, IOException {
		// 정상 파일을 함께 지정해 JSON 파싱 실패가 파일로 가려지지 않는지 확인한다.
		String marker = "malformed-inline-json-private-test-marker";
		String malformed = "{\"type\":\"service_account\",\"private_key\":\"" + marker + "\"";
		var configured = withServiceAccountFile(writeServiceAccount())
				.withPropertyValues(SERVICE_ACCOUNT_PROPERTY + malformed);
		assertSanitizedStartupFailure(configured, marker, output);
	}

	@Test
	@DisplayName("서비스 계정 JSON에 해석할 수 없는 placeholder가 있어도 원문 노출 없이 기동을 중단한다")
	void rejectsUnresolvablePlaceholderWithoutLeakingJson(CapturedOutput output) {
		// Spring이 값을 placeholder로 해석하면 실패 메시지에 원문이 남으므로, 원문 그대로 읽어 고정 오류로 끝나는지 확인한다.
		String marker = "placeholder-json-private-test-marker";
		String json = "{\"type\":\"service_account\",\"private_key\":\"" + marker + "${keepit.missing.value}\"}";
		assertSanitizedStartupFailure(runner.withPropertyValues(SERVICE_ACCOUNT_PROPERTY + json), marker, output);
	}

	@ParameterizedTest(name = "{0} 경로")
	@ValueSource(strings = {"file:", "classpath:", ""})
	@DisplayName("가짜 서비스 계정으로 기본 앱을 만들고 컨텍스트 종료 시 삭제한다")
	void createsAndDeletesDefaultApp(String prefix) throws GeneralSecurityException, IOException {
		// 키는 테스트 실행 중 임시 디렉터리에만 쓰고 클래스패스 경로도 그 디렉터리에서 해석한다.
		Path credentials = writeServiceAccount();
		String location = prefix.equals("file:") ? credentials.toUri().toASCIIString() : prefix + credentials.getFileName();
		try (var loader = new URLClassLoader(new URL[]{tempDirectory.toUri().toURL()}, getClass().getClassLoader())) {
			runner.withClassLoader(loader).withPropertyValues(SERVICE_ACCOUNT_FILE_PROPERTY + location).run(context -> {
				// SDK에 실제로 등록된 앱과 연결·읽기 타임아웃을 확인한다.
				assertThat(context).hasNotFailed();
				FirebaseApp app = FirebaseApp.getInstance();
				assertThat(FirebaseApp.getApps()).containsExactly(app);
				assertThat(app.getName()).isEqualTo(FirebaseApp.DEFAULT_APP_NAME);
				assertThat(app.getOptions().getConnectTimeout()).isEqualTo(3000);
				assertThat(app.getOptions().getReadTimeout()).isEqualTo(5000);
			});
		}

		// 컨텍스트를 닫는 동작으로 전역 앱이 정리됐는지 별도의 정리 코드가 실행되기 전에 검사한다.
		assertThat(FirebaseApp.getApps()).isEmpty();
	}

	@Test
	@DisplayName("이미 초기화된 앱은 두 번째 컨텍스트가 닫혀도 유지한다")
	void onlyDeletesTheAppOwnedByTheContext() throws GeneralSecurityException, IOException {
		// 첫 컨텍스트가 앱을 만들고 같은 경로의 두 번째 컨텍스트는 기존 기본 앱을 사용한다.
		var configured = withServiceAccountFile(writeServiceAccount());
		configured.run(owner -> {
			assertThat(owner).hasNotFailed();
			FirebaseApp original = FirebaseApp.getInstance();
			configured.run(other -> {
				assertThat(other).hasNotFailed();
				assertThat(FirebaseApp.getInstance()).isSameAs(original);
			});

			// 기본 앱의 소유자가 아닌 컨텍스트를 닫아도 앱은 계속 등록돼 있어야 한다.
			assertThat(FirebaseApp.getInstance()).isSameAs(original);
		});
		assertThat(FirebaseApp.getApps()).isEmpty();
	}

	@Test
	@DisplayName("깨진 서비스 계정 JSON은 원문을 남기지 않고 기동을 중단한다")
	void rejectsMalformedServiceAccountJson(CapturedOutput output) throws IOException {
		// JSON 파서가 읽다가 실패할 입력을 만든다. 표시 문자열은 유출 여부를 구별하기 위한 테스트 값이다.
		String marker = "malformed-json-private-test-marker";
		String malformed = "{\"type\":\"service_account\",\"private_key\":\"" + marker + "\"";
		assertSanitizedStartupFailure(withServiceAccountFile(writeFixture(malformed)), marker, output);
	}

	@Test
	@DisplayName("authorized_user JSON은 원문을 남기지 않고 기동을 중단한다")
	void rejectsAuthorizedUserCredentials(CapturedOutput output) throws IOException {
		// 서비스 계정 전용 로더가 사용자 자격 증명 형식을 받아들이지 않는지 확인한다.
		String marker = "authorized-user-private-test-marker";
		String authorizedUser = """
				{
				  "type": "authorized_user",
				  "client_id": "keepit-test-client",
				  "client_secret": "%s",
				  "refresh_token": "keepit-test-refresh"
				}
				""".formatted(marker);
		assertSanitizedStartupFailure(withServiceAccountFile(writeFixture(authorizedUser)), marker, output);
	}

	private ApplicationContextRunner withServiceAccountFile(Path credentials) {
		// 임시 파일을 운영체제에 관계없이 읽을 수 있도록 file: URI로 전달한다.
		return runner.withPropertyValues(SERVICE_ACCOUNT_FILE_PROPERTY + credentials.toUri().toASCIIString());
	}

	private void assertSanitizedStartupFailure(ApplicationContextRunner configured, String marker, CapturedOutput output) {
		configured.run(context -> {
			// 고정 메시지로만 실패하며 SDK 예외가 cause에 붙거나 스택에 입력이 남으면 실패로 본다.
			assertThat(context).hasFailed();
			Throwable failure = context.getStartupFailure();
			assertThat(failure).hasRootCauseExactlyInstanceOf(IllegalStateException.class).hasRootCauseMessage(SETTINGS_ERROR);
			var trace = new StringWriter();
			failure.printStackTrace(new PrintWriter(trace));
			assertThat(trace.toString()).doesNotContain(marker);
		});
		assertThat(output.getAll()).doesNotContain(marker);
		assertThat(FirebaseApp.getApps()).isEmpty();
	}

	private Path writeServiceAccount() throws GeneralSecurityException, IOException {
		// 파일 경로가 필요한 테스트에서만 가짜 서비스 계정을 저장한다.
		return writeFixture(serviceAccountJson());
	}

	private String serviceAccountJson() throws GeneralSecurityException {
		// SDK가 파싱할 RSA 키는 실행마다 생성하고 키 내용은 출력하지 않는다.
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		String encoded = Base64.getMimeEncoder(64, new byte[]{'\n'})
				.encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
		String privateKey = "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----\n";
		return JsonMapper.builder().build().createObjectNode()
				.put("type", "service_account")
				.put("project_id", "keepit-fcm-test")
				.put("private_key_id", "generated-test-key")
				.put("private_key", privateKey)
				.put("client_email", "keepit-test@example.invalid")
				.put("client_id", "1234")
				.put("token_uri", "https://example.invalid/token")
				.toString();
	}

	private Path writeFixture(String content) throws IOException {
		// 각 테스트에 주어진 임시 디렉터리에만 JSON을 저장한다.
		return Files.writeString(tempDirectory.resolve("test-service-account.json"), content, StandardCharsets.UTF_8);
	}
}
