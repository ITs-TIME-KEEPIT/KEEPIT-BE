package com.keepit.clothing.dto;

/**
 * 프로필 올린 옷 목록의 탭 (BRW-220). 옷 상태(ClothingStatus)와 다른 값이다.
 * 거래 중인 옷은 상태가 AVAILABLE이어도 UNAVAILABLE 탭에 들어간다.
 */
public enum UserClothingTab {

	/** 대여 가능: 상태가 AVAILABLE이고 진행 중 거래가 없는 옷 */
	AVAILABLE,

	/** 대여 중지·거래 중: 상태가 PAUSED이거나 진행 중 거래가 있는 옷 */
	UNAVAILABLE

}
