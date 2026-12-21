package com.keepit.user.controller.docs;

import static com.keepit.auth.exception.AuthErrorCode.INVALID_NICKNAME;
import static com.keepit.auth.exception.AuthErrorCode.INVALID_PHONE;
import static com.keepit.auth.exception.AuthErrorCode.INVALID_SIGNUP_TOKEN;
import static com.keepit.auth.exception.AuthErrorCode.NICKNAME_TAKEN;
import static com.keepit.auth.exception.AuthErrorCode.PROFILE_COMPLETED;
import static com.keepit.auth.exception.AuthErrorCode.PROFILE_REQUIRED;
import static com.keepit.auth.exception.AuthErrorCode.REQUIRED_AGREEMENT_MISSING;
import static com.keepit.auth.exception.AuthErrorCode.SUSPENDED;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_BODY;
import static com.keepit.global.response.code.ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER;
import static com.keepit.global.response.code.ErrorResponseCode.UNAUTHORIZED_REQUEST;
import static com.keepit.image.exception.ImageErrorCode.IMAGE_FILE_REQUIRED;
import static com.keepit.image.exception.ImageErrorCode.IMAGE_UPLOAD_FAILED;
import static com.keepit.image.exception.ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT;
import static com.keepit.user.exception.UserErrorCode.INVALID_USER_DELETE_INPUT;
import static com.keepit.user.exception.UserErrorCode.KAKAO_UNLINK_FAILED;
import static com.keepit.user.exception.UserErrorCode.PROFILE_UPDATE_FIELD_REQUIRED;
import static com.keepit.user.exception.UserErrorCode.USER_DELETE_BLOCKED_BY_RENTAL;
import static com.keepit.user.exception.UserErrorCode.USER_DELETE_BLOCKED_BY_REPORT;
import static com.keepit.user.exception.UserErrorCode.USER_NOT_FOUND;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.config.SwaggerConfig;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.dto.UserProfileResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;

/** 회원 프로필과 탈퇴 API의 문서를 모은다. */
@Tag(name = "Users", description = "회원 프로필·탈퇴")
public interface UserApiDocs {

	// 공개 조회에는 전역 인증 요구사항을 적용하지 않고 등록 전 확인 절차를 안내한다.
	@SecurityRequirements()
	@Operation(summary = "닉네임 중복 확인", description = """
			인증이 필요 없는 공개 API다. `Authorization` 헤더 없이 호출한다. `signupToken`이나 `accessToken`을 보내도 검사하지 않는다.

			프로필 등록 전 닉네임 중복 확인 버튼을 눌렀을 때 사용한다. 닉네임은 양끝 ASCII 공백을 제거한 뒤 완성형 한글(가~힣)·영문·숫자 2~10자여야 한다. 대소문자를 구분한다. 탈퇴가 완료되면 기존 닉네임을 즉시 사용할 수 있다. 정지 회원의 닉네임은 계속 사용 중으로 처리한다.

			중복 확인은 닉네임을 예약하지 않는다. 확인한 뒤 다른 회원이 먼저 등록하면 프로필 등록 시 `409 AUTH_409_2`가 반환될 수 있다. 응답은 캐시하지 않는다(`Cache-Control: no-store`).
			""")
	// 파라미터가 빠진 경우와 닉네임 형식이 잘못된 경우를 오류 예시로 구분한다.
	@ApiErrorCodes(
			auth = {INVALID_NICKNAME},
			global = {INVALID_HTTP_MESSAGE_PARAMETER},
			details = {
					@ApiErrorCodes.Detail(code = "AUTH_400_2", summary = "닉네임 입력 오류",
							description = "닉네임이 빈 값이나 공백뿐이거나, 양끝 ASCII 공백을 제거한 뒤 허용하지 않는 문자가 남거나 "
									+ "길이가 2~10자를 벗어난 경우다. DB를 조회하지 않는다. 입력을 고쳐 다시 확인한다."),
					@ApiErrorCodes.Detail(code = "GLOBAL_400_3", summary = "닉네임 파라미터 누락",
							description = "`nickname` 쿼리 파라미터 자체가 없는 경우다. `nickname`을 포함해 다시 요청한다.")
			})
	// 조회에 성공했을 때 사용 가능 여부를 두 가지 응답 예시로 보여 준다.
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "닉네임 조회 성공. `available`이 `true`이면 사용 가능하고 `false`이면 이미 사용 중이다.",
					content = @Content(mediaType = APPLICATION_JSON_VALUE,
							schema = @Schema(ref = "#/components/schemas/SuccessResponseNicknameAvailabilityResponse"),
							examples = {
									@ExampleObject(name = "AVAILABLE", summary = "사용 가능한 닉네임", value = """
											{
											  "success": true,
											  "timestamp": "2026-12-10 14:30:00",
											  "code": "SUCCESS_200",
											  "httpStatus": 200,
											  "message": "호출에 성공했습니다.",
											  "data": {"available": true}
											}
											"""),
									@ExampleObject(name = "TAKEN", summary = "이미 사용 중인 닉네임", value = """
											{
											  "success": true,
											  "timestamp": "2026-12-10 14:30:00",
											  "code": "SUCCESS_200",
											  "httpStatus": 200,
											  "message": "호출에 성공했습니다.",
											  "data": {"available": false}
											}
											""")
							})),
			@ApiResponse(responseCode = "400", description = "닉네임 파라미터가 누락됐거나 입력 형식이 잘못됐다. 입력을 고쳐 다시 확인한다.")
	})
	ResponseEntity<SuccessResponse<NicknameAvailabilityResponse>> checkNicknameAvailability(
			@Parameter(name = "nickname", in = ParameterIn.QUERY, required = true, example = "옷장정리",
					description = "사용 가능 여부를 확인할 닉네임. 양끝 ASCII 공백을 제거한 뒤 완성형 한글(가~힣)·영문·숫자 2~10자만 허용하며 대소문자를 구분한다.")
			String nickname);

	// multipart 요청에서 클라이언트가 보내야 하는 필드와 선택 사진을 문서화한다.
	@Schema(name = "ProfileRegistrationForm", requiredProperties = {"nickname", "phone", "termsAgreed", "privacyAgreed"})
	record ProfileRegistrationForm(
			@Schema(description = "닉네임 (필수). 양끝 ASCII 공백을 제거한 뒤 완성형 한글(가~힣)·영문·숫자 2~10자만 허용하며, 남은 공백과 특수문자는 사용할 수 없다. "
					+ "대소문자만 다르면 다른 닉네임이다. 다른 회원과 같은 닉네임은 사용할 수 없다.")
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

			탈퇴 후 같은 카카오 계정으로 다시 로그인하면 새 회원 ID가 발급된다. 새 등록 토큰으로 프로필을 등록하고 필수 약관에 다시 동의해야 한다.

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
							description = "닉네임이 빈 값이나 공백뿐이거나, 양끝 ASCII 공백을 제거한 뒤 완성형 한글(가~힣)·영문·숫자 이외의 문자가 남거나 "
									+ "길이가 2~10자를 벗어난 경우다. 닉네임을 고쳐 다시 제출한다."),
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
									+ "토큰이 가리키는 회원이 없거나 이미 탈퇴한 경우, 토큰에 담긴 회원 상태나 정보 갱신 시각이 "
									+ "현재와 다른 경우에도 반환된다. 카카오 로그인부터 다시 한다."),
					@ApiErrorCodes.Detail(code = "AUTH_403_1", summary = "정지 회원",
							description = "등록 토큰의 서명·만료·용도 검사와 닉네임·전화번호 검사를 통과했을 때 회원이 정지 상태인 경우다. "
									+ "앱에서 계정 정지 안내를 보여 준다."),
					@ApiErrorCodes.Detail(code = "AUTH_409_1", summary = "이미 등록 완료",
							description = "등록 토큰의 서명·만료·용도 검사와 닉네임·전화번호 검사를 통과했을 때 활성 회원의 프로필이 이미 완료된 경우다. "
									+ "같은 등록 토큰으로 중복 제출했을 때도 반환된다. 카카오 로그인으로 `AUTHENTICATED` 응답을 받는다."),
					@ApiErrorCodes.Detail(code = "AUTH_409_2", summary = "닉네임 중복",
							description = "양끝 ASCII 공백을 뺀 닉네임이 다른 회원의 닉네임과 대소문자까지 같은 경우다. 정지 회원도 중복 검사에 포함된다. "
									+ "중복 확인 후 다른 회원이 먼저 등록한 경우에도 반환된다. 다른 닉네임으로 다시 제출한다."),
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

	// 내 프로필에서는 저장된 전화번호와 옷·대여 거래 개수를 확인할 수 있다.
	@Operation(summary = "내 프로필 조회", description = """
			KEEPIT 액세스 토큰으로 로그인한 회원의 프로필과 옷·대여 거래 개수를 조회한다.

			전화번호(`phone`)는 `/api/v1/users/me`에서만 저장된 문자열 그대로 내려준다. 화면에 마스킹이 필요하면 앱에서 처리한다.
			""")
	// 인증 누락과 요청자 상태에 따른 오류를 안내한다.
	@ApiErrorCodes(auth = {SUSPENDED, PROFILE_REQUIRED}, global = {UNAUTHORIZED_REQUEST})
	// 반환 타입의 스키마를 생성하고 같은 구조의 JSON 성공 예시를 제공한다.
	@ApiResponse(responseCode = "200", description = "내 프로필 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseMyProfileResponse"),
					examples = @ExampleObject(name = "MY_PROFILE", summary = "내 프로필", value = """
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

	// 수정 폼의 세 속성은 모두 선택이며, 생략하면 기존 값을 유지한다.
	@Schema(name = "ProfileUpdateForm")
	record ProfileUpdateForm(
			@Schema(description = "닉네임 (선택). 양끝 일반 공백(U+0020)을 제거한 뒤 완성형 한글·영문·숫자 2~10자. 빈 문자열은 형식 오류다.")
			String nickname,
			@Schema(description = "전화번호 (선택). 하이픈 없이 ASCII 숫자 1~20자리를 문자열로 보낸다. 빈 문자열은 형식 오류다.")
			String phone,
			@Schema(description = "프로필 사진 (선택). 실제 파일 형식과 확장자가 일치하는 JPEG·PNG 파일을 첨부한다.",
					type = "string", format = "binary")
			String profileImage) {}

	// 앱이 화면을 채우고 변경한 항목만 보내도록 인증과 폼 예시를 안내한다.
	@Operation(summary = "내 프로필 수정", description = """
			`Authorization: Bearer <KEEPIT accessToken>`으로 로그인한 본인의 프로필만 수정한다. 응답은 `GET /api/v1/users/me`와 같은 형식이다.

			`multipart/form-data`의 `nickname`, `phone`, `profileImage`는 모두 선택이다. 생략한 항목은 기존 값을 유지한다. `nickname`과 `phone`의 빈 문자열은 형식 오류다. 세 항목을 모두 생략하거나 파일명과 내용이 모두 빈 미선택 사진 파트만 보내면 `400 USER_400_1`을 반환한다.

			닉네임은 양끝 일반 공백(U+0020)을 제거한 뒤 완성형 한글(가~힣)·영문·숫자 2~10자여야 한다. 본인의 현재 닉네임은 다시 저장할 수 있다. 대소문자를 구분한다. 탈퇴가 완료되면 기존 닉네임을 즉시 사용할 수 있다. 정지 회원의 닉네임은 사용할 수 없다.

			전화번호는 ASCII 숫자 1~20자리다. 화면에 `010-1234-5678`로 표시되면 `01012345678`로 보낸다. 앞자리 0을 유지하도록 문자열로 전송한다.

			사진은 실제 형식과 확장자가 일치하는 JPEG·PNG를 첨부한다. 교체가 커밋되면 서버가 옛 사진 삭제를 시도한다. 삭제에 실패해도 수정 성공 응답을 반환한다. 수정 자체가 실패하면 기존 사진과 프로필 값을 유지한다.

			수정 화면 초기값은 `GET /api/v1/users/me`로 채운다. 바뀐 항목만 보내고, 변경 사항이 없으면 요청을 보내지 않는다. 저장에 성공하면 응답의 `data`를 마이페이지에 반영한다.
			""", requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
			content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
					schema = @Schema(implementation = ProfileUpdateForm.class),
					examples = {
							@ExampleObject(name = "NICKNAME_ONLY", summary = "닉네임만 수정",
									value = """
											{"nickname": "새별"}
											"""),
							@ExampleObject(name = "PHOTO_ONLY", summary = "사진만 교체",
									description = "`profileImage` 파트에 `profile.png` 파일의 바이트를 첨부한다.",
									value = """
											{"profileImage": "profile.png"}
											""")
					})))
	// 상태별 오류 본문은 실제 오류 코드와 메시지로 생성한다.
	@ApiErrorCodes(auth = {INVALID_NICKNAME, INVALID_PHONE, SUSPENDED, PROFILE_REQUIRED, NICKNAME_TAKEN},
			image = {IMAGE_FILE_REQUIRED, UNSUPPORTED_IMAGE_FORMAT},
			global = UNAUTHORIZED_REQUEST,
			user = PROFILE_UPDATE_FIELD_REQUIRED,
			details = {
					@ApiErrorCodes.Detail(code = "AUTH_400_2", summary = "닉네임 형식 오류",
							description = "닉네임이 비었거나 양끝 일반 공백을 제거한 뒤 길이 또는 문자 규칙을 위반했다. 닉네임을 고쳐 보낸다."),
					@ApiErrorCodes.Detail(code = "AUTH_400_3", summary = "전화번호 형식 오류",
							description = "전화번호가 비었거나 ASCII 숫자 1~20자리 형식이 아니다. 하이픈과 공백을 빼고 보낸다."),
					@ApiErrorCodes.Detail(code = "USER_400_1", summary = "수정 항목 없음",
							description = "수정할 항목이 없거나 미선택 사진 파트만 보냈다. 변경 사항이 없으면 저장 요청을 보내지 않는다."),
					@ApiErrorCodes.Detail(code = "IMAGE_400_1", summary = "빈 사진 파일",
							description = "파일명은 있지만 내용이 비어 있다. 사진을 다시 선택해 보낸다."),
					@ApiErrorCodes.Detail(code = "IMAGE_400_2", summary = "사진 형식 오류",
							description = "JPEG·PNG 시그니처를 확인할 수 없거나 실제 파일 형식과 확장자가 다르다. 지원하는 파일을 다시 선택한다."),
					@ApiErrorCodes.Detail(code = "GLOBAL_401", summary = "인증 필요",
							description = "유효한 KEEPIT 액세스 토큰이 없다. 토큰을 재발급받거나 다시 로그인한다."),
					@ApiErrorCodes.Detail(code = "AUTH_403_1", summary = "정지 회원",
							description = "회원이 정지 상태다. 계정 정지 안내를 표시한다."),
					@ApiErrorCodes.Detail(code = "AUTH_403_2", summary = "프로필 등록 필요",
							description = "회원이 프로필을 완성하지 않았다. 프로필 등록 화면으로 안내한다."),
					@ApiErrorCodes.Detail(code = "AUTH_409_2", summary = "사용 중인 닉네임",
							description = "정규화한 닉네임을 다른 회원이 사용 중이다. 정지 회원도 포함한다. 다른 닉네임을 입력한다.")
			})
	// 저장 후 마이페이지에서 바로 사용할 수 있도록 내 프로필 조회와 같은 응답 스키마를 참조한다.
	@ApiResponse(responseCode = "200", description = "내 프로필 수정 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseMyProfileResponse"),
					examples = @ExampleObject(name = "UPDATED_MY_PROFILE", summary = "닉네임 수정 후 내 프로필", value = """
							{
							  "success": true,
							  "timestamp": "2026-12-10 14:30:00",
							  "code": "SUCCESS_200",
							  "httpStatus": 200,
							  "message": "호출에 성공했습니다.",
							  "data": {
							    "userId": 42,
							    "nickname": "새별",
							    "profileImageUrl": "/local-images/profiles/42.jpg",
							    "region": {"regionId": 14, "sido": "서울", "sigungu": "마포구"},
							    "phone": "01012345678",
							    "clothesCount": 3,
							    "inProgressRentalCount": 2,
							    "completedRentalCount": 5
							  }
							}
							""")))
	SuccessResponse<MyProfileResponse> updateMyProfile(
			@Parameter(hidden = true) Long userId,
			@Parameter(hidden = true) String nickname,
			@Parameter(hidden = true) String phone,
			@Parameter(hidden = true) MultipartFile profileImage);

	// 인증된 본인만 탈퇴할 수 있으며 사유를 선택하지 않아도 JSON 본문은 필요하다.
	@Operation(summary = "회원 탈퇴", security = @SecurityRequirement(name = SwaggerConfig.BEARER_AUTH),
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

	// 본인의 ID로 조회해도 같은 공개 프로필과 활동 요약을 반환한다.
	@Operation(summary = "회원 프로필 조회", description = """
			KEEPIT 액세스 토큰으로 지정한 회원의 공개 프로필과 활동 요약을 조회한다.
			활동 요약에는 조회 대상 회원의 옷 개수(`clothesCount`), 진행 중 거래 건수(`inProgressRentalCount`), 완료 거래 건수(`completedRentalCount`)가 포함된다.
			본인의 ID로 요청해도 같은 응답 형식을 사용한다. 전화번호는 내 프로필 조회에서 본인에게 제공하며, 다른 회원의 전화번호는 이 응답에 담지 않는다. 거래 상대의 번호는 거래 상세(`GET /api/v1/rentals/{rentalId}`)에서 제공한다.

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
	// 공개 프로필의 가입 시각과 활동 요약이 담긴 JSON 예시를 제공한다.
	@ApiResponse(responseCode = "200", description = "회원 프로필 조회 성공", useReturnTypeSchema = true,
			content = @Content(mediaType = APPLICATION_JSON_VALUE,
					schema = @Schema(ref = "#/components/schemas/SuccessResponseUserProfileResponse"),
					examples = @ExampleObject(name = "USER_PROFILE", summary = "다른 사용자의 공개 프로필", value = """
							{
							  "success": true,
							  "timestamp": "2026-12-10 14:30:00",
							  "code": "SUCCESS_200",
							  "httpStatus": 200,
							  "message": "호출에 성공했습니다.",
							  "data": {
							    "userId": 42,
							    "nickname": "옷장정리중",
							    "profileImageUrl": "/local-images/profiles/42.jpg",
							    "region": {"regionId": 14, "sido": "서울", "sigungu": "마포구"},
							    "joinedAt": "2026-10-08T14:30:00",
							    "clothesCount": 3,
							    "inProgressRentalCount": 2,
							    "completedRentalCount": 5
							  }
							}
							""")))
	SuccessResponse<UserProfileResponse> getUserProfile(
			@Parameter(name = "userId", in = ParameterIn.PATH, required = true, description = "조회할 회원의 ID", example = "42")
			Long userId);

}
