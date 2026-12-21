package com.keepit.rental.dto;

import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;

/** 거래 목록과 상세, 받은 신청에서 회원 정보를 같은 기준으로 표시한다. */
public final class RentalMemberDisplay {

	private RentalMemberDisplay() {
	}

	public static String nickname(User user) {
		// 프로필 미완료 회원의 닉네임도 null이므로 탈퇴 여부는 회원 상태로만 판단한다.
		return isDeleted(user) ? "탈퇴한 회원" : user.getNickname();
	}

	public static String profileImageKey(User user) {
		// 탈퇴 회원의 사진 키는 응답과 URL 발급 양쪽에서 제외한다.
		return isDeleted(user) ? null : user.getProfileImageKey();
	}

	public static String phone(User user) {
		// 거래의 연락처 공개 기한이 남아 있어도 탈퇴 회원의 번호는 숨긴다.
		return isDeleted(user) ? null : user.getPhone();
	}

	private static boolean isDeleted(User user) {
		// 정지 상태나 프로필 누락만으로는 탈퇴 표시를 적용하지 않는다.
		return user.getStatus() == UserStatus.DELETED;
	}
}
