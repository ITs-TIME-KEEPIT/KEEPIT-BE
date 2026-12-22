package com.keepit.auth.controller.docs;

import static com.keepit.auth.exception.AuthErrorCode.PROFILE_REQUIRED;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_BODY;
import static com.keepit.global.response.code.ErrorResponseCode.UNAUTHORIZED_REQUEST;
import static com.keepit.user.exception.UserErrorCode.INVALID_USER_DELETE_INPUT;
import static com.keepit.user.exception.UserErrorCode.KAKAO_UNLINK_FAILED;
import static com.keepit.user.exception.UserErrorCode.USER_DELETE_BLOCKED_BY_RENTAL;
import static com.keepit.user.exception.UserErrorCode.USER_DELETE_BLOCKED_BY_REPORT;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.config.SwaggerConfig;
import com.keepit.global.response.ErrorResponse;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.user.dto.UserDeleteRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** 인증 API의 Swagger 설명을 컨트롤러 구현과 분리한다. */
public final class AuthApiDocs {

	private AuthApiDocs() {
	}

	@Tag(name = "Auth", description = "카카오 모바일 로그인")
	public interface KakaoLogin {

		@Operation(summary = "카카오 모바일 로그인 (AUTH-100)",
				security = @SecurityRequirement(name = SwaggerConfig.KAKAO_BEARER_AUTH), description = """
				앱은 카카오 SDK에서 받은 **카카오 액세스 토큰**을 `Authorization` 요청 헤더에 넣어 로그인한다. `Authorization: Bearer <token>`과 `Authorization: <token>`을 모두 지원한다. 로그인 결과는 프로필 등록 여부에 따라 나뉜다.

				- `PROFILE_REQUIRED` (신규·프로필 미완료 회원): 임시 `signupToken`만 발급된다. **다음 필수 호출은 `POST /api/v1/users/profile`**이다. `Authorization: Bearer <signupToken>`으로 프로필을 제출한다. 등록 성공 응답에서 KEEPIT `accessToken`·`refreshToken`을 받아 저장하고 홈으로 이동한다.
				- `AUTHENTICATED` (프로필 완료 회원): 로그인 응답에서 KEEPIT `accessToken`·`refreshToken`이 바로 발급된다. **다음 필수 API 호출은 없다.** 앱은 두 토큰을 저장하고 홈으로 이동한다.

				프로필 입력 중 앱을 종료하면 다음 카카오 로그인에서도 `PROFILE_REQUIRED`가 반환된다. `signupToken`은 프로필 등록 API에만 사용한다.
				""")
		@ApiResponses({
				@ApiResponse(responseCode = "200", description = "카카오 인증 성공"),
				@ApiResponse(responseCode = "400", description = "Authorization 헤더 누락 또는 형식 오류 (AUTH_400_1)"),
				@ApiResponse(responseCode = "401", description = "유효하지 않거나 다른 앱에 발급된 토큰"),
				@ApiResponse(responseCode = "403", description = "정지 회원"),
				@ApiResponse(responseCode = "502", description = "카카오 서버 통신 실패")
		})
		ResponseEntity<SuccessResponse<LoginResult>> login(@Parameter(hidden = true) String authorization);

		@Operation(summary = "KEEPIT JWT 토큰 재발급",
				security = @SecurityRequirement(name = SwaggerConfig.KEEPIT_REFRESH_BEARER_AUTH), description = """
				KEEPIT 백엔드가 발급한 JWT 리프레시 토큰을 사용해 새 JWT 액세스 토큰과 리프레시 토큰을 발급한다.
				로그인 또는 프로필 등록 응답의 `refreshToken`을 `Authorization` 헤더에 넣는다. `Bearer` 접두사는 생략할 수 있다.
				성공하면 응답의 새 `accessToken`과 `refreshToken`을 저장한다.
				사용한 리프레시 토큰은 교체되므로 재사용할 수 없다.
				""")
		@ApiResponses({
				// 응답 타입을 로그인과 공유하므로, 재발급은 항상 AUTHENTICATED만 반환한다는 예시를 직접 보여 준다.
				@ApiResponse(responseCode = "200", description = "새 KEEPIT JWT 액세스 토큰과 리프레시 토큰 발급",
						content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
								// content를 직접 지정하면 반환 타입 스키마가 빠지므로 로그인과 같은 응답 스키마를 참조한다.
								schema = @Schema(ref = "#/components/schemas/SuccessResponseLoginResult"),
								examples = @ExampleObject(
								name = "AUTHENTICATED", summary = "재발급 성공 (항상 AUTHENTICATED)",
								description = "재발급은 프로필이 완료된 회원에게만 성공하므로 status는 항상 AUTHENTICATED이다. "
										+ "발급하지 않는 signupToken은 null이나 빈 문자열이 아니라 응답에서 필드 자체가 생략된다.",
								value = """
								{
								  "success": true,
								  "timestamp": "2026-12-10 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": {
								    "status": "AUTHENTICATED",
								    "userId": 42,
								    "accessToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiIs...",
								    "refreshToken": "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiIs..."
								  }
								}
								"""))),
				// 실패 응답은 성공 응답 형식이 아니므로 공통 에러 응답 스키마와 실제 에러 코드 예시를 보여 준다.
				@ApiResponse(responseCode = "400", description = "Authorization 헤더 누락 또는 형식 오류 (AUTH_400_4)",
						content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
								schema = @Schema(implementation = ErrorResponse.class),
								examples = @ExampleObject(name = "AUTH_400_4", summary = "리프레시 토큰 누락·형식 오류",
								description = "Authorization 헤더가 없거나, Bearer만 있거나, Bearer가 두 번 붙는 등 토큰 형식이 아닌 경우다.",
								value = """
								{
								  "success": false,
								  "timestamp": "2026-12-10 14:30:00",
								  "code": "AUTH_400_4",
								  "httpStatus": 400,
								  "message": "KEEPIT 리프레시 토큰을 입력해 주세요.",
								  "data": null
								}
								"""))),
				@ApiResponse(responseCode = "401", description = "무효·만료·교체된 리프레시 토큰 (AUTH_401_3)",
						content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
								schema = @Schema(implementation = ErrorResponse.class),
								examples = @ExampleObject(name = "AUTH_401_3", summary = "무효·만료·교체된 리프레시 토큰",
								description = "액세스·등록 토큰을 넣은 경우, 이미 사용한 토큰, 탈퇴·프로필 미완료 회원도 이 응답이다. 카카오 로그인부터 다시 한다.",
								value = """
								{
								  "success": false,
								  "timestamp": "2026-12-10 14:30:00",
								  "code": "AUTH_401_3",
								  "httpStatus": 401,
								  "message": "유효하지 않은 리프레시 토큰입니다. 다시 로그인해 주세요.",
								  "data": null
								}
								"""))),
				@ApiResponse(responseCode = "403", description = "정지 회원 (AUTH_403_1)",
						content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
								schema = @Schema(implementation = ErrorResponse.class),
								examples = @ExampleObject(name = "AUTH_403_1", summary = "정지 회원",
								description = "현재 유효한 리프레시 토큰을 가진 정지 회원에게만 반환한다.",
								value = """
								{
								  "success": false,
								  "timestamp": "2026-12-10 14:30:00",
								  "code": "AUTH_403_1",
								  "httpStatus": 403,
								  "message": "정지된 회원입니다.",
								  "data": null
								}
								""")))
		})
		ResponseEntity<SuccessResponse<LoginResult>> refresh(@Parameter(hidden = true) String authorization);
	}

	@Tag(name = "Auth")
	public interface Logout {

		@Operation(summary = "KEEPIT 로그아웃 (AUTH-160)",
				security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH), description = """
				KEEPIT `accessToken`을 `Authorization: Bearer <accessToken>` 헤더에 넣어 요청한다. 요청 본문은 비워 둔다.
				서버가 요청 토큰의 세션을 삭제하면 같은 세션을 공유하는 모든 기기에서 로그아웃된다.
				이미 종료된 세션의 로그아웃 요청은 `401 GLOBAL_401`을 반환하며 재로그인으로 열린 새 세션은 유지된다.
				앱은 요청 결과와 관계없이 저장한 KEEPIT 토큰을 삭제하고 로그인 화면으로 이동한다. 카카오 SDK 로그아웃도 앱에서 처리한다.
				""")
		// 로그아웃 성공 응답에는 별도 데이터가 없다.
		@ApiResponse(responseCode = "200", description = "로그아웃 성공", useReturnTypeSchema = true,
				content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", summary = "로그아웃 성공", value = """
						{
						  "success": true,
						  "timestamp": "2026-12-10 14:30:00",
						  "code": "SUCCESS_200",
						  "httpStatus": 200,
						  "message": "호출에 성공했습니다.",
						  "data": null
						}
						""")))
		// 공통 오류 예시에 로그아웃에서 각 응답을 받는 조건과 앱 동작을 설명한다.
		@ApiErrorCodes(global = {UNAUTHORIZED_REQUEST}, auth = {SUSPENDED, PROFILE_REQUIRED}, details = {
				@ApiErrorCodes.Detail(code = "GLOBAL_401", summary = "유효한 액세스 토큰 필요",
						description = "토큰이 없거나 만료·무효이거나 이미 로그아웃한 세션의 토큰인 경우에 반환한다. "
								+ "이전 세션의 지연된 로그아웃 요청이 재로그인 뒤 처리돼도 새 세션은 유지된다. "
								+ "앱은 저장한 KEEPIT 토큰을 삭제하고 로그인 화면으로 이동한다."),
				@ApiErrorCodes.Detail(code = "AUTH_403_1", summary = "정지 회원",
						description = "유효한 액세스 토큰으로 요청한 정지 회원에게 반환한다."),
				@ApiErrorCodes.Detail(code = "AUTH_403_2", summary = "프로필 미등록",
						description = "프로필을 등록하지 않은 회원이 `signupToken`으로 요청하면 반환한다.")
		})
		ResponseEntity<SuccessResponse<Void>> logout(@Parameter(hidden = true) Long userId,
				@Parameter(hidden = true) Long sessionId);
	}

	@Tag(name = "Auth")
	public interface UserDelete {

		// 인증된 본인만 탈퇴할 수 있으며 사유를 선택하지 않아도 JSON 본문은 필요하다.
		@Operation(summary = "회원 탈퇴 (AUTH-170)", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
				description = """
						KEEPIT 액세스 토큰으로 본인의 탈퇴를 요청한다. 사유는 회원과 연결하지 않고 저장하며, 선택하지 않으면 `{}`를 보낸다.

						서버가 카카오 연결을 끊고 모든 기기의 KEEPIT 세션을 종료한다. 카카오 ID·닉네임·전화번호·프로필 사진 키·가입 동의 시각과 받은 알림은 즉시 삭제한다.
						거래 기록과 증빙 사진, 신고·손해배상 기록은 보관한다. 같은 카카오 계정으로 재가입해도 새 회원 ID를 발급한다.
						""", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
				content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(implementation = UserDeleteRequest.class),
						examples = {
								@ExampleObject(name = "ETC", summary = "기타 사유 직접 입력", value = """
										{"reasonCode": "ETC", "reasonDetail": "거래 과정에서 확인해야 하는 단계가 많았어요."}
										"""),
								@ExampleObject(name = "CODE_ONLY", summary = "사유 선택", value = """
										{"reasonCode": "NO_DESIRED_CLOTHES"}
										"""),
								@ExampleObject(name = "NO_REASON", summary = "사유 미선택", value = "{}")
						})))
		// 성공한 경우에만 앱에서 토큰을 지우고 로그인 화면으로 이동한다.
		@ApiResponse(responseCode = "200", description = "탈퇴 성공. 앱은 KEEPIT 토큰 두 개를 삭제하고 로그인 화면으로 이동한다.",
				useReturnTypeSchema = true,
				headers = @Header(name = "Cache-Control", description = "no-store", schema = @Schema(type = "string", example = "no-store")),
				content = @Content(mediaType = APPLICATION_JSON_VALUE,
						examples = @ExampleObject(name = "SUCCESS_200", summary = "탈퇴 성공", value = """
								{
								  "success": true,
								  "timestamp": "2026-12-20 14:30:00",
								  "code": "SUCCESS_200",
								  "httpStatus": 200,
								  "message": "호출에 성공했습니다.",
								  "data": null
								}
								""")))
		// 공통 인증 오류 외에 사유 입력, 거래·신고 상태, 카카오 연결 해제 오류를 구분한다.
		@ApiErrorCodes(user = {INVALID_USER_DELETE_INPUT, USER_DELETE_BLOCKED_BY_RENTAL, USER_DELETE_BLOCKED_BY_REPORT, KAKAO_UNLINK_FAILED},
				global = INVALID_HTTP_MESSAGE_BODY, details = {
						@ApiErrorCodes.Detail(code = "USER_400_2", summary = "탈퇴 사유 오류",
								description = "사유 코드가 잘못됐거나 기타 사유가 500자를 넘었다. 코드와 입력 길이를 확인한 뒤 다시 제출한다."),
						@ApiErrorCodes.Detail(code = "GLOBAL_400_2", summary = "요청 본문 오류",
								description = "본문이 없거나 JSON 형식이 잘못됐다. 사유가 없어도 빈 JSON 객체 `{}`를 보낸다."),
						@ApiErrorCodes.Detail(code = "USER_409_1", summary = "진행 중인 거래",
								description = "빌리거나 빌려준 거래가 진행 중이다. 로그인 상태를 유지하고 거래가 끝난 뒤 다시 요청한다. 처리 중인 신고도 있으면 이 오류가 먼저 반환된다."),
						@ApiErrorCodes.Detail(code = "USER_409_2", summary = "처리 중인 신고",
								description = "참여한 거래에 접수 또는 검토 중인 신고가 있다. 로그인 상태를 유지하고 신고 처리가 끝난 뒤 다시 요청한다."),
						@ApiErrorCodes.Detail(code = "USER_502_1", summary = "카카오 연결 끊기 실패",
								description = "탈퇴 처리가 취소됐다. 로그인 상태를 유지하고 잠시 후 같은 KEEPIT 액세스 토큰으로 다시 요청한다.")
				})
		ResponseEntity<SuccessResponse<Void>> deleteUser(@Parameter(hidden = true) Long userId,
				@Parameter(hidden = true) Long sessionId, UserDeleteRequest userDeleteRequest);
	}

}
