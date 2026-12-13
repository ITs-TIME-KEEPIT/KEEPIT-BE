package com.keepit.user.controller;

import com.keepit.auth.dto.LoginResult;
import com.keepit.global.response.SuccessResponse;
import com.keepit.user.controller.docs.UserProfileApiDocs;
import com.keepit.user.dto.NicknameAvailabilityResponse;
import com.keepit.user.service.ProfileRegistrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class ProfileRegistrationController implements UserProfileApiDocs {

	private final ProfileRegistrationService registration;

	@GetMapping("/nickname/availability")
	@Override
	public ResponseEntity<SuccessResponse<NicknameAvailabilityResponse>> checkNicknameAvailability(
			@RequestParam("nickname") String nickname) {
		// 다른 회원이 바로 등록할 수 있으므로 조회 결과를 캐시하지 않는다.
		var result = registration.checkNicknameAvailability(nickname);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok(result));
	}

	@PostMapping(value = "/profile", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@Override
	public ResponseEntity<SuccessResponse<LoginResult>> register(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			// 필수 입력이 빠지거나 동의 값이 Boolean으로 변환되지 않으면 서비스 호출 전에 거절한다.
			@RequestParam String nickname, @RequestParam String phone,
			@RequestParam Boolean termsAgreed, @RequestParam Boolean privacyAgreed,
			@RequestParam(required = false) MultipartFile profileImage) {
		// 저장이 커밋된 후에만 일반 로그인 토큰을 캐시할 수 없는 응답으로 반환한다.
		var result = registration.register(authorization, nickname, phone, termsAgreed, privacyAgreed, profileImage);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.ok(result));
	}

}
