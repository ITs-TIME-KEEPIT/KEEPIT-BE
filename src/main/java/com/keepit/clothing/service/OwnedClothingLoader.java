package com.keepit.clothing.service;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.clothing.repository.ClothingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 등록자가 자기 옷을 바꾸는 기능(대여 중지·재개, 수정, 삭제)의 공통 진입점.
 * 옷 행을 먼저 잠근 뒤 삭제 여부와 본인 여부를 확인해, 확인부터 변경까지 다른 요청(대여 신청·수락 등)이 끼어들지 못하게 한다.
 *
 * <p>잠금은 호출한 서비스의 트랜잭션이 끝날 때 풀리므로, 트랜잭션 없이 부르면 바로 실패하게 한다(MANDATORY).
 */
@Component
@RequiredArgsConstructor
public class OwnedClothingLoader {

	private final ClothingRepository clothingRepository;

	/**
	 * 옷 행을 FOR UPDATE로 잠그고 돌려준다.
	 * 없거나 삭제된 옷이면 CLOTHING_404_1(남의 옷이어도 404), 본인 옷이 아니면 CLOTHING_403_1.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Clothing lockOwned(Long userId, Long clothesId) {
		// 옷 행을 먼저 잠근다(대여 파트와 같은 PK 기준 잠금). 삭제 여부는 잠근 뒤 확인한다
		Clothing clothing = clothingRepository.findByIdForUpdate(clothesId)
				.filter(found -> !found.isDeleted())
				.orElseThrow(() -> new ClothingException(ClothingErrorCode.CLOTHING_NOT_FOUND));

		// 등록자 본인만 바꿀 수 있다. owner는 LAZY지만 id만 읽으므로 추가 조회가 없다
		if (!clothing.getOwner().getId().equals(userId)) {
			throw new ClothingException(ClothingErrorCode.NOT_CLOTHING_OWNER);
		}
		return clothing;
	}

}
