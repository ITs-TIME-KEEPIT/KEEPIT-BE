package com.keepit.user.controller.docs;

import static com.keepit.auth.exception.AuthErrorCode.PROFILE_REQUIRED;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER;
import static com.keepit.global.response.code.ErrorResponseCode.UNAUTHORIZED_REQUEST;
import static com.keepit.user.exception.UserErrorCode.USER_NOT_FOUND;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.UserProfileResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@Tag(name = "Users", description = "회원 프로필")
public interface ProfileQueryApiDocs {

	// 내 프로필에서는 저장된 전화번호와 옷·대여 거래 개수를 확인할 수 있다.
	@Operation(summary = "내 프로필 조회", description = """
			KEEPIT 액세스 토큰으로 로그인한 회원의 프로필과 옷·대여 거래 개수를 조회한다.

			전화번호(`phone`)는 `/api/v1/me`에서만 저장된 문자열 그대로 내려준다. 화면에 마스킹이 필요하면 앱에서 처리한다.
			""")
	// 인증 누락과 요청자 상태에 따른 오류를 안내한다.
	@ApiErrorCodes(auth = {SUSPENDED, PROFILE_REQUIRED}, global = {UNAUTHORIZED_REQUEST})
	// 반환 타입의 스키마를 생성하고 같은 구조의 JSON 성공 예시를 제공한다.
	@ApiResponse(responseCode = "200", description = "내 프로필 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseMyProfileResponse"),
					examples = @ExampleObject(name = "MY_PROFILE", summary = "사진이 없는 내 프로필", value = """
							{
							  "success": true,
							  "timestamp": "2026-12-10 14:30:00",
							  "code": "SUCCESS_200",
							  "httpStatus": 200,
							  "message": "호출에 성공했습니다.",
							  "data": {
							    "userId": 42,
							    "nickname": "옷장정리중",
							    "profileImageUrl": null,
							    "region": {"regionId": 14, "sido": "서울", "sigungu": "마포구"},
							    "phone": "01012345678",
							    "clothesCount": 3,
							    "inProgressRentalCount": 2,
							    "completedRentalCount": 5
							  }
							}
							""")))
	SuccessResponse<MyProfileResponse> getMyProfile(@Parameter(hidden = true) Long userId);

	// 공개 프로필은 본인의 ID로 조회해도 같은 네 필드를 반환한다.
	@Operation(summary = "회원 프로필 조회", description = """
			KEEPIT 액세스 토큰으로 지정한 회원의 공개 프로필(`userId`, `nickname`, `profileImageUrl`, `region`)을 조회한다.
			본인의 ID로 요청해도 같은 네 필드를 반환한다.

			조회 대상이 없거나 탈퇴·정지 상태이거나 프로필을 완성하지 않았으면 `404 USER_404_1`을 반환한다.
			회원의 상태가 드러나지 않도록 네 경우 모두 같은 코드와 메시지를 반환한다.
			""")
	// 잘못된 경로 ID와 조회할 수 없는 대상을 별도 오류 예시로 안내한다.
	@ApiErrorCodes(auth = {SUSPENDED, PROFILE_REQUIRED}, global = {INVALID_HTTP_MESSAGE_PARAMETER, UNAUTHORIZED_REQUEST},
			user = USER_NOT_FOUND,
			details = {
					@ApiErrorCodes.Detail(code = "GLOBAL_400_3", summary = "회원 ID 형식 오류",
							description = "`userId`를 정수로 해석할 수 없는 경우다. 경로의 회원 ID를 확인한다."),
					@ApiErrorCodes.Detail(code = "USER_404_1", summary = "조회할 수 없는 회원",
							description = "대상이 없거나 탈퇴·정지·프로필 미완성 상태인 경우에 모두 같은 응답을 반환한다.")
			})
	// 공개 응답 스키마와 공개 필드만 담긴 JSON 예시를 연결한다.
	@ApiResponse(responseCode = "200", description = "회원 프로필 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseUserProfileResponse"),
					examples = @ExampleObject(name = "USER_PROFILE", summary = "사진이 없는 회원의 공개 프로필", value = """
							{
							  "success": true,
							  "timestamp": "2026-12-10 14:30:00",
							  "code": "SUCCESS_200",
							  "httpStatus": 200,
							  "message": "호출에 성공했습니다.",
							  "data": {
							    "userId": 42,
							    "nickname": "옷장정리중",
							    "profileImageUrl": null,
							    "region": {"regionId": 14, "sido": "서울", "sigungu": "마포구"}
							  }
							}
							""")))
	SuccessResponse<UserProfileResponse> getUserProfile(
			@Parameter(name = "userId", in = ParameterIn.PATH, required = true, description = "조회할 회원의 ID", example = "42")
			Long userId);

}
