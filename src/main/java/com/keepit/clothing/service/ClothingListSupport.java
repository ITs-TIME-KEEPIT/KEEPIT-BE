package com.keepit.clothing.service;

import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.clothing.repository.ClothingRentalPeriodRow;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.global.s3.FileUploader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 옷 목록(내 옷 목록·프로필 올린 옷 목록)이 함께 쓰는 카드 재료 조회.
 * 한 묶음의 옷 id로 한 번씩만 조회한다(N+1 방지). 트랜잭션은 부르는 서비스의 것을 쓴다.
 */
@Component
@RequiredArgsConstructor
class ClothingListSupport {

	private final ClothingRepository clothingRepository;
	private final ClothingPhotoRepository photoRepository;
	private final FileUploader fileUploader;

	/** 옷마다 대표 사진 URL. 사진이 없는 옷은 맵에 없다(카드에는 null). 기준은 홈 목록과 같다. */
	Map<Long, String> thumbnailUrls(List<Long> clothingIds) {
		Map<Long, String> urls = new HashMap<>();
		// 옷마다 sort_order, id 순으로 정렬돼 오므로 처음 나온 사진이 대표 사진이다
		for (ClothingPhoto photo : photoRepository.findByClothingIdsAndPart(clothingIds,
				ClothingQueryService.THUMBNAIL_PART)) {
			urls.putIfAbsent(photo.getClothing().getId(), photo.getImageKey());
		}
		urls.replaceAll((clothingId, key) -> fileUploader.getUrl(key));
		return urls;
	}

	/**
	 * 옷마다 진행 중 거래(수락 이후 반납 확인 전) 기간 전부를 시작일 순으로 묶는다. 거래가 없는 옷은 맵에 없다.
	 * 한 옷에 기간이 겹치지 않는 진행 중 거래가 여러 건 있을 수 있다(대여 파트는 기간 겹침만 막는다).
	 * TODO: #51 병합 후 상태 상수를 ClothingRentalStatuses.IN_PROGRESS로 옮긴다(12/06 결정 5).
	 */
	Map<Long, List<InProgressRental>> inProgressRentals(List<Long> clothingIds) {
		// 쿼리가 옷 id, 시작일 순으로 주므로 묶은 목록도 시작일 순이다
		return clothingRepository.findRentalPeriods(clothingIds, ClothingManageService.IN_PROGRESS_RENTAL_STATUSES)
				.stream()
				.collect(Collectors.groupingBy(ClothingRentalPeriodRow::clothingId,
						Collectors.mapping(row -> new InProgressRental(row.startDate(), row.endDate()),
								Collectors.toList())));
	}

}
