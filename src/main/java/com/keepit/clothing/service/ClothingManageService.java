package com.keepit.clothing.service;

import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 등록자가 자기 옷을 관리하는 기능(MYP-610). 지금은 대여 중지·재개(#49)이고, 수정(#51)·삭제(#52)도 여기에 둔다.
 * 모든 기능은 OwnedClothingLoader로 옷 행을 잠그고 본인 확인을 한 뒤 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class ClothingManageService {

	private final OwnedClothingLoader ownedClothingLoader;

	/**
	 * 대여 중지(PAUSED)·재개(AVAILABLE). 이미 그 상태여도 성공으로 처리한다(12/06 결정).
	 * 중지하면 홈 목록에서 빠지고 새 대여 신청이 막히며(대여 파트가 AVAILABLE만 받음), 상세는 계속 조회된다.
	 */
	@Transactional
	public ClothingRentalStatusResponse changeRentalStatus(Long userId, Long clothesId, ClothingStatus status) {
		// 옷 행 잠금 + 삭제·본인 확인
		Clothing clothing = ownedClothingLoader.lockOwned(userId, clothesId);

		// 상태 변경(같은 상태면 값이 그대로라 UPDATE도 나가지 않는다)
		clothing.changeStatus(status);
		return new ClothingRentalStatusResponse(clothing.getId(), clothing.getStatus());
	}

}
