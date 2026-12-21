package com.keepit.global.oauth.kakao;

/** 이번 요청으로 연결을 끊은 경우와 이미 끊긴 경우를 구분한다. */
public enum KakaoUnlinkResult {
	UNLINKED,
	ALREADY_UNLINKED
}
