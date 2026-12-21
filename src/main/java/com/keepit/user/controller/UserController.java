package com.keepit.user.controller;

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.response.SuccessResponse;
import com.keepit.user.controller.docs.UserApiDocs;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import com.keepit.user.dto.UserDeleteRequest;
import com.keepit.user.dto.UserProfileResponse;
import com.keepit.user.service.ProfileService;
import com.keepit.user.service.UserDeleteService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.annotation.CurrentSecurityContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 회원 프로필 등록·수정·조회와 본인 탈퇴를 처리한다. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class UserController implements UserApiDocs {

	private final ProfileService profileService;
	private final UserDeleteService userDeleteService;

	@GetMapping("/users/nickname/availability")
	@Override
	public ResponseEntity<SuccessResponse<NicknameAvailabilityResponse>> checkNicknameAvailability(
			@RequestParam("nickname") String nickname) {
		// 다른 회원이 바로 등록할 수 있으므로 조회 결과를 캐시하지 않는다.
		var result = profileService.checkNicknameAvailability(nickname);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok(result));
	}

	@PostMapping(value = "/users/profile", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Override
	public ResponseEntity<SuccessResponse<LoginResult>> register(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			// 필수 입력이 빠지거나 동의 값이 Boolean으로 변환되지 않으면 서비스 호출 전에 거절한다.
			@RequestParam String nickname, @RequestParam String phone,
			@RequestParam Boolean termsAgreed, @RequestParam Boolean privacyAgreed,
			@RequestParam(required = false) MultipartFile profileImage) {
		// 저장이 커밋된 후에만 일반 로그인 토큰을 캐시할 수 없는 응답으로 반환한다.
		var result = profileService.register(authorization, nickname, phone, termsAgreed, privacyAgreed, profileImage);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok(result));
	}

	// 고정 경로 /users/me는 회원 ID 경로보다 우선한다.
	@GetMapping("/users/me")
	@Override
	public SuccessResponse<MyProfileResponse> getMyProfile(@AuthenticationPrincipal Long userId) {
		// 보안 필터에서 확인한 회원 ID로 본인의 프로필을 조회한다.
		return SuccessResponse.ok(profileService.getMyProfile(userId));
	}

	@PatchMapping(value = "/users/me", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Override
	public SuccessResponse<MyProfileResponse> updateMyProfile(@AuthenticationPrincipal Long userId,
			@RequestParam(value = "nickname", required = false) String nickname,
			@RequestParam(value = "phone", required = false) String phone,
			@RequestParam(value = "profileImage", required = false) MultipartFile profileImage) {
		// 보안 필터에서 확인한 회원 ID로 본인의 프로필만 수정한다.
		return SuccessResponse.ok(profileService.updateMyProfile(userId, nickname, phone, profileImage));
	}

	@PostMapping("/users/me/delete")
	@Override
	public ResponseEntity<SuccessResponse<Void>> deleteUser(@AuthenticationPrincipal Long userId,
			@CurrentSecurityContext(expression = "authentication.details") Long sessionId,
			@RequestBody UserDeleteRequest userDeleteRequest) {
		// 인증 당시의 세션으로만 탈퇴하도록 회원 ID와 세션 ID를 함께 전달한다.
		userDeleteService.deleteUser(userId, sessionId, userDeleteRequest);

		// 탈퇴가 커밋된 뒤에만 캐시할 수 없는 빈 성공 응답을 보낸다.
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok());
	}

	@GetMapping("/users/{userId}")
	@Override
	public SuccessResponse<UserProfileResponse> getUserProfile(@PathVariable("userId") Long userId) {
		// 경로의 회원 ID로 공개 프로필을 조회한다.
		return SuccessResponse.ok(profileService.getUserProfile(userId));
	}

}
