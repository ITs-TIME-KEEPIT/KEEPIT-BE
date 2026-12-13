package com.keepit.user.controller;

import com.keepit.global.response.SuccessResponse;
import com.keepit.user.controller.docs.ProfileQueryApiDocs;
import com.keepit.user.dto.MyProfileResponse;
import com.keepit.user.dto.UserProfileResponse;
import com.keepit.user.service.ProfileQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class ProfileQueryController implements ProfileQueryApiDocs {

	private final ProfileQueryService profileQueryService;

	@GetMapping("/me")
	@Override
	public SuccessResponse<MyProfileResponse> getMyProfile(@AuthenticationPrincipal Long userId) {
		// 보안 필터에서 확인한 회원 ID로 본인의 프로필을 조회한다.
		return SuccessResponse.ok(profileQueryService.getMyProfile(userId));
	}

	@GetMapping("/users/{userId}")
	@Override
	public SuccessResponse<UserProfileResponse> getUserProfile(@PathVariable("userId") Long userId) {
		// 경로의 회원 ID로 공개 프로필을 조회한다.
		return SuccessResponse.ok(profileQueryService.getUserProfile(userId));
	}

}
