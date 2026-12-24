package com.keepit.global.firebase;

import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ResourceLoader;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class FirebaseInitializer {

	private static final String SERVICE_ACCOUNT_PROPERTY = "firebase.service-account";
	private static final String SERVICE_ACCOUNT_ENV = "FIREBASE_SERVICE_ACCOUNT";
	// 부트가 붙이는 전체 설정 묶음은 개별 출처와 중복되므로 원문 조회에서 제외한다.
	private static final String ATTACHED_SOURCE_NAME = "configurationProperties";

	private final ResourceLoader resourceLoader;
	private final Environment environment;

	// 서버는 키 JSON 전체를 환경변수로 받는다. 값이 있으면 파일 위치보다 우선한다.
	private String serviceAccountJson;

	// 로컬은 키 파일 위치(파일명, file:, classpath:)를 받는다.
	@Value("${firebase.service-account-file:}")
	private String serviceAccountFile;

	private FirebaseApp initializedApp;

	@PostConstruct
	public void initialize() {
		// 키 JSON은 placeholder 해석 없이 원문으로 읽어, 해석 실패 메시지에 키가 남지 않게 한다.
		serviceAccountJson = readRawServiceAccountJson();

		// 키가 설정되지 않은 환경에서는 Firebase 초기화를 건너뛴다.
		if (serviceAccountJson.isBlank() && serviceAccountFile.isBlank()) {
			log.info("Firebase 서비스 계정 키가 설정되지 않아 초기화를 건너뜀");
			return;
		}

		// 이미 등록된 Firebase 앱이 있으면 중복 초기화를 막는다.
		if (!FirebaseApp.getApps().isEmpty()) {
			return;
		}

		// 키를 읽고 닫은 뒤 초기화한 앱만 기록해 종료 시 소유권을 구분한다.
		try {
			initializedApp = FirebaseApp.initializeApp(loadOptions());
		} catch (IOException | RuntimeException exception) {
			// 키 정보가 노출되지 않도록 고정 메시지로 기동을 중단한다.
			throw new IllegalStateException("Firebase 서비스 계정 설정 오류");
		}

		log.info("Firebase 초기화 완료");
	}

	private FirebaseOptions loadOptions() throws IOException {
		// 서비스 계정 키만 받아들이고 발송 연결과 응답 대기 시간에 상한을 둔다.
		try (InputStream serviceAccount = openServiceAccount()) {
			return FirebaseOptions.builder()
					.setCredentials(ServiceAccountCredentials.fromStream(serviceAccount))
					.setConnectTimeout(3000)
					.setReadTimeout(5000)
					.build();
		}
	}

	private String readRawServiceAccountJson() {
		// 명시한 설정(firebase.service-account)이 있으면 그 값을, 없으면 환경변수 원문을 우선순위 순서로 찾는다.
		if (!(environment instanceof ConfigurableEnvironment configurable)) {
			return "";
		}
		for (String name : new String[]{SERVICE_ACCOUNT_PROPERTY, SERVICE_ACCOUNT_ENV}) {
			for (PropertySource<?> source : configurable.getPropertySources()) {
				if (ATTACHED_SOURCE_NAME.equals(source.getName())) {
					continue;
				}
				Object value = source.getProperty(name);
				if (value != null) {
					return value.toString();
				}
			}
		}
		return "";
	}

	private InputStream openServiceAccount() throws IOException {
		// JSON이 설정돼 있으면 파일 위치는 보지 않아, 잘못된 JSON이 이전 파일 키로 가려지지 않게 한다.
		if (!serviceAccountJson.isBlank()) {
			return new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8));
		}

		// 기존 로컬 파일명은 클래스패스에서 읽고 file:과 classpath: 경로는 그대로 사용한다.
		String location = serviceAccountFile;
		if (!location.startsWith("file:") && !location.startsWith(ResourceLoader.CLASSPATH_URL_PREFIX)) {
			location = ResourceLoader.CLASSPATH_URL_PREFIX + location;
		}
		return resourceLoader.getResource(location).getInputStream();
	}

	@PreDestroy
	void deleteOwnedApp() {
		// 다른 컨텍스트가 등록한 앱은 유지하고 이 컨텍스트가 만든 앱만 해제한다.
		if (initializedApp != null) {
			initializedApp.delete();
			initializedApp = null;
		}
	}
}
