package com.keepit.rental;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제로 만들어지는 Swagger 문서에서 대여 API 스키마가 섞이지 않는지 확인한다.
 * springdoc은 클래스 이름이 같으면 스키마를 하나로 합치므로, 중첩 record 이름이 겹치면 다른 API 문서가 깨진다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RentalApiDocsTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	JsonMapper jsonMapper;

	@ParameterizedTest
	@CsvSource({"/api/v1/clothes/{clothesId}/rentals, post, 신청 처리 중 신청자가 탈퇴한 경우",
			"/api/v1/rentals/{rentalId}/accept, patch, 수락 처리 중 옷 주인이나 대여자가 탈퇴한 경우"})
	void 신청과_수락은_참여자_탈퇴_오류의_발생_상황을_구분한다(String path, String method, String situation) throws Exception {
		// 각 경로의 409 응답에서 같은 오류 코드에 서로 다른 상황 설명이 붙는지 확인한다.
		byte[] body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsByteArray();
		JsonNode operation = jsonMapper.readTree(body).path("paths").path(path).path(method);
		JsonNode conflict = operation.at("/responses/409/content/application~1json");
		assertThat(conflict.at("/schema/$ref").asString()).isEqualTo("#/components/schemas/ErrorResponse");
		JsonNode example = conflict.at("/examples/RENTAL_409_8");
		assertThat(example.path("description").asString()).contains(situation);

		// 신청에서도 서버가 실제로 반환하는 공통 메시지와 상태 코드를 유지한다.
		JsonNode value = example.path("value");
		assertThat(value.path("code").asString()).isEqualTo("RENTAL_409_8");
		assertThat(value.path("httpStatus").asInt()).isEqualTo(409);
		assertThat(value.path("message").asString()).isEqualTo("거래 참여자의 회원 상태로 인해 거래를 진행할 수 없습니다.");
	}

	@ParameterizedTest
	@CsvSource({"/api/v1/clothes/{clothesId}/rentals, post", "/api/v1/rentals/{rentalId}, get"})
	void protectedRentalOperationsDocumentAuthenticationErrors(String path, String method) throws Exception {
		// 개별 오류 선언이 없는 대여 API에도 공통 401·403 응답과 코드별 예시가 있어야 한다.
		String responses = "$.paths['" + path + "']." + method + ".responses";
		String unauthorized = responses + "['401'].content['application/json']";
		String forbidden = responses + "['403'].content['application/json']";
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(unauthorized + ".schema['$ref']").value("#/components/schemas/ErrorResponse"))
				.andExpect(jsonPath(unauthorized + ".examples.*.value.code", Matchers.contains("GLOBAL_401")))
				.andExpect(jsonPath(forbidden + ".schema['$ref']").value("#/components/schemas/ErrorResponse"))
				.andExpect(jsonPath(forbidden + ".examples.*.value.code",
						Matchers.containsInAnyOrder("AUTH_403_1", "AUTH_403_2")));
	}

	@Test
	void 거래_상세_문서는_번호_공개_규칙과_완료_거래_예시를_보여준다() throws Exception {
		// 실제 OpenAPI 문서에서 새 필드마다 공개 조건이 설명되는지 확인한다.
		byte[] body = mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
		JsonNode document = jsonMapper.readTree(body);
		JsonNode properties = document.at("/components/schemas/RentalDetailResponse/properties");
		assertThat(properties.at("/counterpartPhone/description").asString())
				.contains("저장된 문자열 그대로", "ACCEPTED", "HANDED_OVER", "RECEIVED", "RETURNED", "phoneHiddenAt", "탈퇴", "null");
		assertThat(properties.at("/counterpartProfileImageUrl/description").asString())
				.contains("번호 공개와 상관없이", "null");
		assertThat(properties.at("/phoneHiddenAt/description").asString())
				.contains("완료 시각 + 7일", "완료된 거래", "기한이 지나도");

		// 거래 상세 성공 응답은 반환 타입 스키마와 두 개의 이름 있는 예시를 사용한다.
		JsonNode operation = document.path("paths").path("/api/v1/rentals/{rentalId}").path("get");
		assertThat(operation.path("description").asString()).contains("phoneHiddenAt", "탈퇴");
		JsonNode success = operation.at("/responses/200/content/application~1json");
		assertThat(success.at("/schema/$ref").asString())
				.isEqualTo("#/components/schemas/SuccessResponseRentalDetailResponse");
		JsonNode examples = success.path("examples");
		assertThat(examples.propertyNames()).containsExactlyInAnyOrder("CONTACT_VISIBLE", "CONTACT_HIDDEN");

		// 두 예시 모두 성공 응답과 상세 필드 전체를 포함하고 숨김 기한을 유지한다.
		JsonNode visible = examples.at("/CONTACT_VISIBLE/value");
		JsonNode hidden = examples.at("/CONTACT_HIDDEN/value");
		for (JsonNode example : new JsonNode[] {visible, hidden}) {
			assertThat(example.propertyNames()).containsExactlyInAnyOrder(
					"success", "timestamp", "code", "httpStatus", "message", "data");
			assertThat(example.path("code").asString()).isEqualTo("SUCCESS_200");
			assertThat(example.path("data").propertyNames()).containsExactlyInAnyOrderElementsOf(properties.propertyNames());
			assertThat(example.at("/data/status").asString()).isEqualTo("COMPLETED");
			assertThat(example.at("/data/phoneHiddenAt").asString()).isEqualTo("2026-11-30T18:00:00");
		}

		// 숨김 기한에 도달한 예시에도 사진을 제공하고 번호만 JSON null로 표시한다.
		assertThat(visible.at("/data/counterpartPhone").asString()).isEqualTo("01012345678");
		assertThat(hidden.at("/data/counterpartPhone").isNull()).isTrue();
		assertThat(hidden.at("/data/counterpartProfileImageUrl").asString()).isEqualTo("/local-images/profiles/1.jpg");
	}

	@Test
	void 체크포인트_사진_스키마는_옷_상세_사진과_따로_보인다() throws Exception {
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				// 옷 상세 Photo는 원래 필드 그대로
				.andExpect(jsonPath("$.components.schemas.Photo.properties.imageUrl").exists())
				.andExpect(jsonPath("$.components.schemas.Photo.properties.sortOrder").exists())
				// 체크포인트 등록·비교는 각자 이름
				.andExpect(jsonPath("$.components.schemas.CheckpointPhotoUploadItem.properties.imageId").exists())
				.andExpect(jsonPath("$.components.schemas.CheckpointPhoto.properties.imageUrl").exists())
				.andExpect(jsonPath("$.components.schemas.CheckpointStage.properties.step").exists())
				// 화면이 단계 간 경과 시간을 보여주므로 스키마에 드러나 있어야 한다
				.andExpect(jsonPath("$.components.schemas.CheckpointStage.properties.elapsedMinutesFromPrevious.type")
						.value("integer"));
	}

	@Test
	void 연휴_안내_스키마는_이름이_겹치지_않고_마감일이_빌_수_있다고_적혀_있다() throws Exception {
		// 연휴 안내는 비용 확인 응답에만 붙는다. 다른 스키마 이름과 겹치면 문서가 섞인다
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.components.schemas.RentalQuoteResponse.properties.holidayDeliveryNotice")
						.exists())
				.andExpect(jsonPath("$.components.schemas.HolidayDeliveryNotice.properties.deliveryCutoffDate.description")
						.value(Matchers.containsString("공지가 나오기 전이면 null")))
				.andExpect(jsonPath("$.components.schemas.HolidayDeliveryNotice.properties.expectedArrivalDate")
						.exists());
	}

	@Test
	void 공휴일_스키마는_다른_날짜_타입과_이름이_겹치지_않는다() throws Exception {
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.components.schemas.PublicHolidayDate.properties.date").exists())
				.andExpect(jsonPath("$.components.schemas.PublicHolidayDate.properties.name").exists())
				// 막힌 날짜는 사유를 담는 따로 있는 스키마다
				.andExpect(jsonPath("$.components.schemas.UnavailableDate.properties.reason").exists())
				.andExpect(jsonPath("$.components.schemas.RentalAvailabilityResponse.properties.holidays").exists());
	}

	@Test
	void 사진_등록_단계에는_RETURN_WASHED가_보이지_않는다() throws Exception {
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(
						"$.paths['/api/v1/rentals/{rentalId}/checkpoints/{stage}/photos'].post.parameters[?(@.name=='stage')].schema.enum[*]",
						Matchers.containsInAnyOrder("HANDOVER", "RECEIVE", "RETURN")));
	}

	@Test
	void 내_거래_내역은_탭_이름을_키로_내려주고_커서_파라미터가_보인다() throws Exception {
		String operation = "$.paths['/api/v1/users/me/rentals'].get";
		mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				// 탭 이름이 그대로 응답 키라서 프론트가 키로 탭을 고른다
				.andExpect(jsonPath("$.components.schemas.MyRentalTabsResponse.properties.BORROWER").exists())
				.andExpect(jsonPath("$.components.schemas.MyRentalTabsResponse.properties.OWNER").exists())
				// 묶음 모양은 알림·옷 목록과 같고, 카드 스키마는 이름이 겹치지 않는다
				.andExpect(jsonPath("$.components.schemas.MyRentalListResponse.properties.content").exists())
				.andExpect(jsonPath("$.components.schemas.MyRentalListResponse.properties.nextCursor").exists())
				.andExpect(jsonPath("$.components.schemas.MyRentalListResponse.properties.hasNext").exists())
				.andExpect(jsonPath("$.components.schemas.MyRentalResponse.properties.rentalId").exists())
				.andExpect(jsonPath("$.components.schemas.SuccessResponseMyRentalTabsResponse").exists())
				// 탭은 선택이고(생략하면 두 탭), 커서와 개수로 다음 묶음을 받는다
				.andExpect(jsonPath(operation + ".parameters[?(@.name=='role')].required").value(false))
				.andExpect(jsonPath(operation + ".parameters[?(@.name=='cursor')]").exists())
				.andExpect(jsonPath(operation + ".parameters[?(@.name=='size')]").exists());
	}

}
