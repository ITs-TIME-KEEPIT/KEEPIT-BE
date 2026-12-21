package com.keepit.global.oauth.kakao;

import com.keepit.global.oauth.kakao.dto.KakaoTokenInfo;
import com.keepit.global.oauth.kakao.dto.KakaoUnlinkResponse;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class KakaoOAuthClient {

	private static final String TOKEN_INFO_URI = "https://kapi.kakao.com/v1/user/access_token_info";
	private static final String UNLINK_URI = "https://kapi.kakao.com/v1/user/unlink";
	private final RestClient restClient;
	private final KakaoProperties properties;

	@Autowired
	public KakaoOAuthClient(KakaoProperties properties, Environment environment) {
		this(createRestClient(), properties);

		// 배포 환경에서는 키 누락을 첫 탈퇴 요청까지 미루지 않고 기동 시점에 알린다.
		if (environment.matchesProfiles("dev", "prod") && !properties.hasAdminKey()) {
			throw new IllegalStateException("KAKAO_ADMIN_KEY 설정이 필요합니다.");
		}
	}

	private static RestClient createRestClient() {
		// 두 API의 대기 시간은 동일하게 제한하고 인증 헤더는 요청별로 지정한다.
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(Duration.ofSeconds(3));
		factory.setReadTimeout(Duration.ofSeconds(5));
		return RestClient.builder().requestFactory(factory).build();
	}

	KakaoOAuthClient(RestClient restClient, KakaoProperties properties) {
		this.restClient = restClient;
		this.properties = properties;
	}

	public KakaoUnlinkResult unlink(long kakaoId) {
		// 키가 없는 로컬 환경이나 유효하지 않은 회원번호로는 요청을 보내지 않는다.
		if (!properties.hasAdminKey() || kakaoId <= 0) {
			throw new RestClientException("카카오 연결 해제 요청을 보낼 수 없습니다.");
		}

		// 연결이 거부되거나 DNS 조회에 실패한 경우에만 즉시 한 번 더 시도한다.
		for (int attempt = 1; attempt <= 2; attempt++) {
			try {
				return requestUnlink(kakaoId);
			} catch (ResourceAccessException failure) {
				// 시간 초과처럼 카카오가 이미 처리했을 수 있는 오류는 재전송하지 않는다.
				Throwable cause = failure.getCause();
				if (!(cause instanceof ConnectException || cause instanceof UnknownHostException)) {
					break;
				}
			} catch (RestClientException | HttpMessageConversionException failure) {
				// HTTP 오류와 응답 해석 실패는 이미 처리됐을 수 있어 재전송하지 않는다.
				break;
			}
		}

		// 원본 예외에 포함될 수 있는 인증 정보와 응답 본문을 호출자에게 전달하지 않는다.
		throw new RestClientException("카카오 연결 해제에 실패했습니다.");
	}

	private KakaoUnlinkResult requestUnlink(long kakaoId) {
		// 카카오가 대상을 구분할 수 있도록 회원번호를 정밀도 손실 없이 문자열로 보낸다.
		var form = new LinkedMultiValueMap<String, String>();
		form.add("target_id_type", "user_id");
		form.add("target_id", Long.toString(kakaoId));
		// 어드민 키는 연결 끊기 요청에만 넣어 토큰 정보 조회와 인증 방식을 구분한다.
		return restClient.post()
				.uri(UNLINK_URI)
				.header(HttpHeaders.AUTHORIZATION, "KakaoAK " + properties.adminKey())
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form)
				.exchange((request, response) -> {
					// 200과 400 외에는 본문에 어떤 코드가 있어도 연결 해제 성공으로 보지 않는다.
					int status = response.getStatusCode().value();
					if (status != 200 && status != 400) {
						throw new RestClientException("카카오 연결 해제 HTTP 오류");
					}

					// 정상 응답도 요청한 회원번호와 일치해야 성공으로 처리한다.
					var body = response.bodyTo(KakaoUnlinkResponse.class);
					if (body != null && status == 200 && body.matchesId(kakaoId)) {
						return KakaoUnlinkResult.UNLINKED;
					}
					// 응답을 받지 못해 다시 요청했다면 이미 연결이 끊긴 상태도 성공으로 본다.
					if (body != null && status == 400 && body.isAlreadyUnlinked()) {
						return KakaoUnlinkResult.ALREADY_UNLINKED;
					}
					throw new RestClientException("카카오 연결 해제 결과를 확인할 수 없습니다.");
				});
	}

	public KakaoTokenInfo getTokenInfo(String accessToken) {
		// 토큰 정보 조회에는 사용자 액세스 토큰만 보낸다.
		return restClient.get()
				.uri(TOKEN_INFO_URI)
				.headers(headers -> headers.setBearerAuth(accessToken))
				.retrieve()
				.body(KakaoTokenInfo.class);
	}
}
