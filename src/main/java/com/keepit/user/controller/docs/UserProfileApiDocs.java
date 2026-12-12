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

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.response.SuccessResponse;
import com.keepit.global.swagger.ApiErrorCodes;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Users", description = "회원 프로필")
public interface UserProfileApiDocs {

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
	// 등록과 사진 저장 경로의 오류 코드를 선언하면 응답 스키마와 예시가 자동으로 생성된다.
	@ApiErrorCodes(
			auth = {INVALID_NICKNAME, INVALID_PHONE, REQUIRED_AGREEMENT_MISSING, INVALID_SIGNUP_TOKEN,
					SUSPENDED, PROFILE_COMPLETED, NICKNAME_TAKEN},
			image = {IMAGE_FILE_REQUIRED, UNSUPPORTED_IMAGE_FORMAT, IMAGE_UPLOAD_FAILED},
			global = {INVALID_HTTP_MESSAGE_PARAMETER})
	// 상태별 설명에는 앱에서 사용자에게 안내할 다음 동작을 적는다.
	@ApiResponses({
			@ApiResponse(responseCode = "200", description = "프로필 등록 및 로그인 완료"),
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
