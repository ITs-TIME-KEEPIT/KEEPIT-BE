package com.keepit.clothing.service;

import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.dto.UserClothingCardResponse;
import com.keepit.clothing.dto.UserClothingListResponse;
import com.keepit.clothing.dto.UserClothingTab;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.repository.ClothingTabCountRow;
import com.keepit.rental.entity.RentalStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 프로필 올린 옷 목록 조회 (BRW-220, GET /api/v1/users/{userId}/clothes).
 * 회원 확인은 하지 않는다: 없는 회원·탈퇴·프로필 미완료 회원이면 빈 목록과 개수 0(회원 404는 프로필 조회 API 몫, 12/06 결정).
 * 쿼리는 옷 개수와 상관없이 한 묶음에 4번이다: 옷 목록, 대표 사진, 진행 중 거래 기간, 탭 개수(빈 묶음이면 목록·탭 개수 2번).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserClothingQueryService {

	/**
	 * 탭 조건(ClothingRepository.AVAILABLE_TAB_CONDITION)에 넣는 값. 대여 가능 탭의 옷 상태와 진행 중 거래 상태.
	 * TODO: #51 병합 후 진행 중 상태 상수를 ClothingRentalStatuses.IN_PROGRESS로 옮긴다(12/06 결정 5).
	 */
	private static final ClothingStatus AVAILABLE_STATUS = ClothingStatus.AVAILABLE;
	private static final Set<RentalStatus> IN_PROGRESS = ClothingManageService.IN_PROGRESS_RENTAL_STATUSES;

	private final ClothingRepository clothingRepository;
	private final ClothingListSupport listSupport;

	/**
	 * 그 회원이 올린 옷(삭제 제외) 중 탭에 맞는 옷을 최신 등록순으로 size개씩 주고, 탭별 개수를 함께 준다.
	 * 조회하는 사람과 관계없이 같은 결과다(본인 userId로 불러도 같음).
	 */
	public UserClothingListResponse getUserList(Long userId, UserClothingTab tab, Long cursor, int size) {
		// 탭에 맞는 옷만 cursor보다 작은 id부터 size개 가져온다(Slice가 하나 더 읽어 다음 묶음 여부를 판단)
		boolean available = tab == UserClothingTab.AVAILABLE;
		Slice<Clothing> slice = clothingRepository.findOwnedInTab(userId, available, AVAILABLE_STATUS, IN_PROGRESS,
				cursor, PageRequest.ofSize(size));
		List<Clothing> clothes = slice.getContent();

		// 카드 재료(대표 사진·진행 중 거래)는 이 묶음의 옷 id로 한 번씩만 조회한다. 빈 묶음이면 조회하지 않는다
		List<UserClothingCardResponse> content = List.of();
		if (!clothes.isEmpty()) {
			List<Long> clothingIds = clothes.stream().map(Clothing::getId).toList();
			Map<Long, String> thumbnails = listSupport.thumbnailUrls(clothingIds);
			Map<Long, List<InProgressRental>> inProgressRentals = listSupport.inProgressRentals(clothingIds);
			content = clothes.stream()
					.map(clothing -> toCard(clothing, thumbnails.get(clothing.getId()),
							inProgressRentals.getOrDefault(clothing.getId(), List.of())))
					.toList();
		}

		// 탭 개수는 목록과 같은 탭 조건으로 매번 센다. 옷이 없으면 sum이 null이라 0으로 채운다
		ClothingTabCountRow counts = clothingRepository.countOwnedTabs(userId, AVAILABLE_STATUS, IN_PROGRESS);
		long availableCount = counts == null || counts.availableCount() == null ? 0 : counts.availableCount();
		long unavailableCount = counts == null || counts.unavailableCount() == null ? 0 : counts.unavailableCount();

		// 다음 묶음이 있으면 이번 묶음의 마지막 id가 다음 커서가 된다
		Long nextCursor = slice.hasNext() ? clothes.get(clothes.size() - 1).getId() : null;
		return new UserClothingListResponse(content, nextCursor, slice.hasNext(), availableCount, unavailableCount);
	}

	private static UserClothingCardResponse toCard(Clothing clothing, String thumbnailUrl,
			List<InProgressRental> inProgressRentals) {
		return new UserClothingCardResponse(
				clothing.getId(),
				thumbnailUrl,
				clothing.getTitle(),
				clothing.getCategory(),
				clothing.getSize(),
				RegionResponse.from(clothing.getRegion()),
				clothing.getRentalFee(),
				clothing.getLaundryBy(),
				clothing.isDeliveryAvailable(),
				clothing.getCreatedAt(),
				clothing.getStatus(),
				inProgressRentals);
	}

}
