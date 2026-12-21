package com.keepit.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 정의되지 않은 사유를 USER_400_2로 처리하기 위해 코드는 문자열로 받는다. */
@Schema(description = "탈퇴 사유는 회원과 연결하지 않고 저장한다. 사유가 없으면 빈 JSON 객체 {}를 보낸다.")
public record UserDeleteRequest(
		@Schema(type = "string", requiredMode = Schema.RequiredMode.NOT_REQUIRED,
				allowableValues = {"NO_DESIRED_CLOTHES", "RENTAL_PROCESS_DIFFICULT", "USING_ANOTHER_SERVICE", "ETC"},
				description = """
						탈퇴 사유 코드. 생략하거나 null을 보낼 수 있다. 대소문자를 구분하며 빈 문자열과 공백은 허용하지 않는다.

						- `NO_DESIRED_CLOTHES` 원하는 옷이 없어요
						- `RENTAL_PROCESS_DIFFICULT` 거래 과정이 번거로워요
						- `USING_ANOTHER_SERVICE` 다른 서비스를 써요
						- `ETC` 기타
						""")
		String reasonCode,
		@Schema(maxLength = 500, requiredMode = Schema.RequiredMode.NOT_REQUIRED,
				description = "직접 입력한 사유. `reasonCode`가 `ETC`일 때만 저장하고 그 밖에는 무시한다. "
						+ "양끝 공백을 제거한 뒤 유니코드 코드포인트 기준 최대 500자이며, 빈 값은 저장하지 않는다.")
		String reasonDetail) {

	// 요청이 문자열로 변환되더라도 사유 코드와 직접 입력을 노출하지 않는다.
	@Override
	public String toString() {
		return "[탈퇴 사유 비공개]";
	}
}
