package com.keepit.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제로 만들어지는 Swagger 문서에서 신고 API 스키마가 다른 도메인과 섞이지 않는지 확인한다.
 * springdoc은 클래스 이름이 같으면 스키마를 하나로 합치므로 이름이 겹치면 다른 API 문서가 깨진다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ReportApiDocsTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	JsonMapper jsonMapper;

	@Test
	void 신고_API_문서에_유형_여섯_개와_선택인_상세_내용이_있다() throws Exception {
		JsonNode document = apiDocs();

		// 신고 접수 엔드포인트가 문서에 있고 201 응답을 돌려준다.
		JsonNode operation = document.path("paths").path("/api/v1/rentals/{rentalId}/reports").path("post");
		assertThat(operation.isMissingNode()).as("신고 접수 엔드포인트가 문서에 없다").isFalse();
		assertThat(operation.path("responses").path("201").isMissingNode()).isFalse();

		// 요청 스키마의 유형은 화면의 여섯 가지와 같고, 필수는 유형 하나뿐이다.
		JsonNode request = document.at("/components/schemas/ReportCreateRequest");
		assertThat(request.at("/properties/type/enum").valueStream().map(JsonNode::asString))
				.containsExactly("DAMAGE_WASHABLE", "DAMAGE_REPAIRABLE", "DAMAGE_UNWEARABLE",
						"DELAY", "NO_SHOW", "ETC");
		assertThat(request.at("/required").valueStream().map(JsonNode::asString)).containsExactly("type");
		assertThat(request.at("/properties/content/maxLength").asInt()).isEqualTo(1000);

		// 상세 내용을 생략한 예시가 함께 있어 프론트가 선택 항목임을 알 수 있다.
		JsonNode examples = operation.path("requestBody").path("content")
				.path("application/json").path("examples");
		assertThat(examples.path("TYPE_ONLY").path("value").toString()).doesNotContain("content");
	}

	@Test
	void 신고_스키마_이름은_다른_도메인과_겹치지_않는다() throws Exception {
		JsonNode schemas = apiDocs().at("/components/schemas");

		// 신고 응답은 신고 id만 담은 전용 스키마로 남아야 한다.
		assertThat(schemas.at("/ReportIdResponse/properties/reportId").isMissingNode()).isFalse();
		assertThat(schemas.at("/SuccessResponseReportIdResponse").isMissingNode()).isFalse();
		// 대여 쪽 id 응답과 섞이지 않았는지 함께 본다.
		assertThat(schemas.at("/RentalIdResponse/properties/rentalId").isMissingNode()).isFalse();
	}

	private JsonNode apiDocs() throws Exception {
		byte[] body = mvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
		return jsonMapper.readTree(body);
	}

}
