package com.keepit.user.controller.docs;

import static com.keepit.auth.exception.AuthErrorCode.INVALID_NICKNAME;
import static com.keepit.auth.exception.AuthErrorCode.INVALID_PHONE;
import static com.keepit.auth.exception.AuthErrorCode.INVALID_SIGNUP_TOKEN;
import static com.keepit.auth.exception.AuthErrorCode.NICKNAME_TAKEN;
import static com.keepit.auth.exception.AuthErrorCode.PROFILE_COMPLETED;
import static com.keepit.auth.exception.AuthErrorCode.REQUIRED_AGREEMENT_MISSING;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER;
import static com.keepit.image.exception.ImageErrorCode.IMAGE_FILE_REQUIRED;
import static com.keepit.image.exception.ImageErrorCode.IMAGE_UPLOAD_FAILED;
import static com.keepit.image.exception.ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Users", description = "회원 프로필")
public interface UserProfileApiDocs {

	ResponseEntity<SuccessResponse<NicknameAvailabilityResponse>> checkNicknameAvailability(
			@Parameter(description = "사용 가능 여부를 확인할 닉네임") String nickname);

	// multipart 요청에서 클라이언트가 보내야 하는 필드와 선택 사진을 문서화한다.
	@Schema(name = "ProfileRegistrationForm", requiredProperties = {"nickname", "phone", "termsAgreed", "privacyAgreed"})
	record ProfileRegistrationForm(
			@Schema(description = "닉네임 (필수). 유니코드 문자·결합문자·숫자, 공백, 점·밑줄·하이픈·가운뎃점·아포스트로피 허용. 앞뒤 공백 제거 후 유니코드 코드 포인트 기준 2~10자. 다른 회원과 중복 불가")
			String nickname,
			@Schema(description = "전화번호 (필수). 공백·하이픈 없이 ASCII 숫자 1~20자리")
			String phone,
			@Schema(description = "서비스 이용약관 동의 (필수). 등록하려면 true를 보낸다.", example = "true")
			Boolean termsAgreed,
			@Schema(description = "개인정보 처리방침 동의 (필수). 등록하려면 true를 보낸다.", example = "true")
			Boolean privacyAgreed,
			@Schema(description = "프로필 사진 (선택). JPEG·PNG, 파일명 확장자가 실제 형식과 같아야 함",
					type = "string", format = "binary")
			String profileImage) {}

	// 폼은 요청 본문 스키마에 모아 표시하고 등록 토큰은 헤더로 안내한다.
	@Operation(summary = "회원 프로필 등록", description = """
			먼저 로그인 API를 호출해 `data.status=PROFILE_REQUIRED`와 `data.signupToken`을 받아야 한다. 현재 카카오 로그인은 `POST /api/v1/auth/kakao/login`이다.

			받은 `signupToken`을 `Authorization: Bearer <signupToken>`으로 보내 닉네임·전화번호와 선택 사항인 사진을 등록한다. `Authorization: <signupToken>`처럼 Bearer 접두사를 생략해도 된다. 서비스 이용약관(`termsAgreed`)과 개인정보 처리방침(`privacyAgreed`)은 모두 필수이며, 두 필드에 `true`를 보낸다. 성공 응답에는 `data.status=AUTHENTICATED`와 KEEPIT `accessToken`·`refreshToken`이 들어 있다. 이후 필수 API 호출은 없으며 앱은 토큰을 저장하고 홈으로 이동한다.
			""", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
			content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
					schema = @Schema(implementation = ProfileRegistrationForm.class))))
	// 코드별 발생 조건과 앱의 다음 동작을 예시에 붙여 같은 HTTP 상태의 오류를 구분한다.
	@ApiErrorCodes(
			auth = {INVALID_NICKNAME, INVALID_PHONE, REQUIRED_AGREEMENT_MISSING, INVALID_SIGNUP_TOKEN,
					SUSPENDED, PROFILE_COMPLETED, NICKNAME_TAKEN},
			image = {IMAGE_FILE_REQUIRED, UNSUPPORTED_IMAGE_FORMAT, IMAGE_UPLOAD_FAILED},
			global = {INVALID_HTTP_MESSAGE_PARAMETER},
			details = {
					@ApiErrorCodes.Detail(code = "AUTH_400_2", summary = "닉네임 입력 오류",
							description = "닉네임에 빈 문자열이나 공백만 보냈거나 태그·제어 문자 등 허용되지 않는 문자가 들어간 경우다. "
									+ "앞뒤 공백을 뺀 길이가 유니코드 코드 포인트 기준 2~10자를 벗어난 경우에도 반환된다. 닉네임을 고쳐 다시 제출한다."),
					@ApiErrorCodes.Detail(code = "AUTH_400_3", summary = "전화번호 입력 오류",
							description = "전화번호에 빈 문자열을 보냈거나 하이픈·공백·+·전각 숫자 등 ASCII 숫자(0~9) 이외의 문자가 들어간 경우다. "
									+ "21자리 이상인 경우에도 반환된다. 전화번호를 ASCII 숫자 1~20자리로 고쳐 다시 제출한다."),
					@ApiErrorCodes.Detail(code = "AUTH_400_5", summary = "필수 약관 미동의",
							description = "`termsAgreed`나 `privacyAgreed` 중 하나라도 `false`로 해석되는 경우다(`false`, `no`, `off`, `0`). "
									+ "같은 화면에서 두 필수 동의를 다시 확인한 뒤 제출한다."),
					@ApiErrorCodes.Detail(code = "IMAGE_400_1", summary = "빈 사진 파일",
							description = "파일명은 있지만 내용이 비어 있는 사진을 보낸 경우다. 사진을 다시 선택하거나 빼고 제출한다. "
									+ "파일을 선택하지 않아 파일명과 내용이 모두 빈 입력은 사진 없이 처리한다."),
					@ApiErrorCodes.Detail(code = "IMAGE_400_2", summary = "지원하지 않는 사진 형식",
							description = "파일 앞부분에서 JPEG·PNG 형식의 서명을 확인할 수 없거나, 파일명에 확장자가 없거나, "
									+ "확장자가 감지된 형식과 다른 경우다. JPEG(`.jpg`, `.jpeg`) 또는 PNG(`.png`) 사진을 선택해 다시 제출한다."),
					@ApiErrorCodes.Detail(code = "GLOBAL_400_3", summary = "필수 필드 누락·형식 오류",
							description = "`nickname`, `phone`, `termsAgreed`, `privacyAgreed` 중 하나가 누락됐거나, 동의 값이 비어 있거나 "
									+ "공백뿐이거나 불리언으로 변환할 수 없는 값(`abc` 등)인 경우다. 서비스가 등록 토큰을 검사하기 전에 반환된다. "
									+ "필수 필드를 채우고 두 동의 값을 `true`로 다시 제출한다."),
					@ApiErrorCodes.Detail(code = "AUTH_401_2", summary = "등록 토큰 오류",
							description = "등록 토큰이 없거나 헤더 형식이 잘못됐거나, 토큰이 만료·위조됐거나, 액세스·리프레시 토큰을 보낸 경우다. "
									+ "토큰이 가리키는 회원이 없거나, 가입 상태 비교 단계에서 토큰에 담긴 상태나 회원 정보 갱신 시각이 "
									+ "현재와 다른 경우(예: 탈퇴 전 토큰)에도 반환된다. 카카오 로그인부터 다시 한다."),
					@ApiErrorCodes.Detail(code = "AUTH_403_1", summary = "정지 회원",
							description = "등록 토큰의 서명·만료·용도 검사와 닉네임·전화번호 검사를 통과했을 때 회원이 정지 상태인 경우다. "
									+ "앱에서 계정 정지 안내를 보여 준다."),
					@ApiErrorCodes.Detail(code = "AUTH_409_1", summary = "이미 등록 완료",
							description = "등록 토큰의 서명·만료·용도 검사와 닉네임·전화번호 검사를 통과했을 때 활성 회원의 프로필이 이미 완료된 경우다. "
									+ "같은 등록 토큰으로 중복 제출했을 때도 반환된다. 카카오 로그인으로 `AUTHENTICATED` 응답을 받는다."),
					@ApiErrorCodes.Detail(code = "AUTH_409_2", summary = "닉네임 중복",
							description = "앞뒤 공백을 뺀 닉네임이 다른 회원의 닉네임과 중복된 경우다. 탈퇴 회원도 중복 검사에 포함되며 "
									+ "DB에서 대소문자나 악센트만 다른 값은 같은 닉네임으로 처리한다. 다른 닉네임으로 다시 제출한다."),
					@ApiErrorCodes.Detail(code = "IMAGE_500_1", summary = "사진 저장 실패",
							description = "사진 형식을 확인하려고 파일 앞부분을 읽는 중 입출력 오류가 발생했거나 저장소에 사진을 올리지 못한 경우다. "
									+ "잠시 후 다시 제출한다.")
			})
	// 상태별 설명에는 앱에서 사용자에게 안내할 다음 동작을 적는다.
	@ApiResponses({
			// 공용 로그인 스키마를 참조하면서 등록 성공의 실제 JSON 필드와 상태를 예시로 표시한다.
			@ApiResponse(responseCode = "200", description = "프로필 등록 및 로그인 완료",
					content = @Content(mediaType = APPLICATION_JSON_VALUE,
							schema = @Schema(ref = "#/components/schemas/SuccessResponseLoginResult"),
							examples = @ExampleObject(name = "AUTHENTICATED", summary = "등록 성공 (항상 AUTHENTICATED)",
									description = "프로필 등록에 성공하면 `data.status`는 항상 `AUTHENTICATED`이며 `signupToken` 필드는 생략된다. "
											+ "앱은 응답의 `accessToken`과 `refreshToken`을 저장하고 홈으로 이동한다.",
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
			@ApiResponse(responseCode = "400", description = "필수 필드 누락, 입력 형식 오류, 필수 약관 미동의 또는 사진 오류. 입력을 수정하고 두 필수 동의를 다시 확인한 뒤 제출한다."),
			@ApiResponse(responseCode = "401", description = "프로필 등록 토큰 누락·만료·무효. 로그인 절차를 다시 시작한다."),
			@ApiResponse(responseCode = "403", description = "정지된 회원에게 계정 정지 상태를 안내한다."),
			@ApiResponse(responseCode = "409", description = "AUTH_409_1이면 등록이 이미 끝났으므로 다시 로그인한다. AUTH_409_2이면 다른 닉네임으로 제출한다."),
			@ApiResponse(responseCode = "500", description = "서버에서 등록을 완료하지 못했다. 잠시 후 다시 제출한다.")
	})
	ResponseEntity<SuccessResponse<LoginResult>> register(
			@Parameter(name = "Authorization", in = ParameterIn.HEADER, description = "프로필 등록 토큰. `Bearer <signupToken>`과 `<signupToken>`을 모두 지원한다") String authorization,
			@Parameter(hidden = true) String nickname,
			@Parameter(hidden = true) String phone,
			@Parameter(hidden = true) Boolean termsAgreed,
			@Parameter(hidden = true) Boolean privacyAgreed,
			@Parameter(hidden = true) MultipartFile profileImage);
}
