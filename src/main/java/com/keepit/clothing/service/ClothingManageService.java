package com.keepit.clothing.service;

import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.rental.entity.RentalStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 등록자가 자기 옷을 관리하는 기능(MYP-610). 대여 중지·재개(#49)와 삭제(#52)이고, 수정(#51)도 여기에 둔다.
 * 모든 기능은 OwnedClothingLoader로 옷 행을 잠그고 본인 확인을 한 뒤 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class ClothingManageService {

	/**
	 * 옷을 삭제할 수 없게 하는 진행 중 거래 상태: 수락 이후 주인의 반납 확인(COMPLETED) 전까지.
	 * 대여 파트의 RESERVED_STATUSES(날짜를 막는 상태)와 지금은 같지만, 삭제 규칙은 clothing이 따로 정한다.
	 * 대기 신청(REQUESTED)은 막지 않는다(12/06 결정, 수락 차단은 대여 파트에 요청).
	 */
	public static final Set<RentalStatus> IN_PROGRESS_RENTAL_STATUSES = EnumSet.of(
			RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED, RentalStatus.RETURNED);

	private final OwnedClothingLoader ownedClothingLoader;
	private final ClothingRepository clothingRepository;
	private final Clock clock;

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

	/**
	 * 옷 삭제(soft delete). 진행 중 거래가 있으면 CLOTHING_409_1, 이미 삭제된 옷은 CLOTHING_404_1.
	 * 사진 행과 이미지 파일은 남긴다(거래 내역·체크포인트 비교가 계속 읽는다).
	 *
	 * <p>READ_COMMITTED: 옷 행 잠금을 얻은 뒤의 거래 조회가, 잠금을 기다리는 동안 커밋된 수락을 반드시 보게 한다
	 * (대여 파트 수락·신청과 같은 격리 수준).
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void delete(Long userId, Long clothesId) {
		// 옷 행 잠금 + 삭제·본인 확인. 같은 옷의 수락·전달 등은 이 트랜잭션이 끝날 때까지 기다린다
		Clothing clothing = ownedClothingLoader.lockOwned(userId, clothesId);

		// 수락 이후 반납 확인 전인 거래가 있으면 삭제하지 않는다
		if (clothingRepository.existsRentalInStatuses(clothing.getId(), IN_PROGRESS_RENTAL_STATUSES)) {
			throw new ClothingException(ClothingErrorCode.CLOTHING_IN_PROGRESS_RENTAL);
		}

		// 삭제 시각만 기록한다. 목록·상세에서 빠지고 새 대여 신청도 막힌다
		clothing.delete(LocalDateTime.now(clock));
	}

}
