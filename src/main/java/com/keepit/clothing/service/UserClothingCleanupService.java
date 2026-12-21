package com.keepit.clothing.service;

import com.keepit.clothing.repository.ClothingColorRepository;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.repository.ClothingUnavailablePeriodRepository;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 회원 탈퇴 트랜잭션에서 옷과 이미지를 정리하고 호출자가 삭제할 파일 키를 반환한다. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class UserClothingCleanupService {

	private final ClothingRepository clothingRepository;
	private final ClothingColorRepository colorRepository;
	private final ClothingUnavailablePeriodRepository unavailablePeriodRepository;
	private final ClothingPhotoRepository photoRepository;
	private final ImageRepository imageRepository;
	private final Clock clock;

	public List<String> cleanUp(Long userId) {
		// 등록 사진을 먼저 정리해야 이번에 참조가 끊긴 이미지까지 찾을 수 있다.
		cleanUpClothing(userId);

		// 옷을 등록하지 않은 회원도 미연결 이미지나 교체된 거래 사진을 올렸을 수 있다.
		List<Image> unused = imageRepository.findUnreferencedByUploaderIdForUpdate(userId);
		// 정리할 이미지가 없으면 파일 삭제 요청도 생기지 않는다.
		if (unused.isEmpty()) {
			return List.of();
		}

		// DB 행만 지우고 파일 삭제는 호출자가 커밋 후에 처리하도록 키를 돌려준다.
		imageRepository.deleteAllByIdInBatch(unused.stream().map(Image::getId).toList());
		return unused.stream().map(Image::getImageKey).toList();
	}

	private void cleanUpClothing(Long userId) {
		// 일반 목록에서 이미 숨긴 옷도 신청 이력이 없으면 물리 삭제한다.
		List<Long> clothingIds = clothingRepository.findAllIdsByOwnerId(userId);
		// 옷이 없더라도 미사용 이미지는 따로 정리하므로 옷 정리만 건너뛴다.
		if (clothingIds.isEmpty()) {
			return;
		}

		// 신청 이력이 있는 옷은 거래 증빙과 하위 행을 보존하고 노출만 중단한다.
		Set<Long> retainedIds = clothingRepository.findIdsWithRentalHistory(clothingIds);
		if (!retainedIds.isEmpty()) {
			clothingRepository.softDeleteByIds(retainedIds, LocalDateTime.now(clock));
		}

		// 외래 키로 옷을 참조하는 하위 행을 먼저 삭제한 뒤 옷을 지운다.
		List<Long> unusedIds = clothingIds.stream().filter(id -> !retainedIds.contains(id)).toList();
		if (!unusedIds.isEmpty()) {
			colorRepository.deleteByClothingIds(unusedIds);
			unavailablePeriodRepository.deleteByClothingIds(unusedIds);
			photoRepository.deleteByClothingIds(unusedIds);
			clothingRepository.deleteAllByIdInBatch(unusedIds);
		}
	}
}
