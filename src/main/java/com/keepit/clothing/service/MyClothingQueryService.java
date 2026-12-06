package com.keepit.clothing.service;

import com.keepit.clothing.dto.MyClothingCardResponse;
import com.keepit.clothing.dto.MyClothingCardResponse.InProgressRental;
import com.keepit.clothing.dto.MyClothingListResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.clothing.repository.ClothingRentalPeriodRow;
import com.keepit.clothing.repository.ClothingRentalSummaryRow;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.global.s3.FileUploader;
import com.keepit.rental.entity.RentalStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 내 옷 목록 조회 (MYP-610, GET /api/v1/me/clothes).
 * 쿼리는 옷 개수와 상관없이 한 묶음에 4번이다: 옷 목록, 대표 사진, 진행 중 거래 기간, 대여 집계(빈 묶음이면 옷 목록 1번).
 * 대여 정보는 대여 파트 코드를 고치지 않고 clothing 쪽 JPQL로 Rental을 읽는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MyClothingQueryService {

	private final ClothingRepository clothingRepository;
	private final ClothingPhotoRepository photoRepository;
	private final FileUploader fileUploader;
	private final Clock clock;

	/**
	 * 로그인 회원이 올린 옷(삭제 제외)을 최신 등록순으로 size개씩 준다(커서 방식).
	 * status가 null이면 AVAILABLE·PAUSED 모두 준다.
	 */
	public MyClothingListResponse getMyList(Long ownerId, ClothingStatus status, Long cursor, int size) {
		// 본인 옷만 cursor보다 작은 id부터 size개 가져온다(Slice가 하나 더 읽어 다음 묶음 여부를 판단)
		Slice<Clothing> slice = clothingRepository.findMyList(ownerId, status, cursor, PageRequest.ofSize(size));
		List<Clothing> clothes = slice.getContent();
		if (clothes.isEmpty()) {
			return new MyClothingListResponse(List.of(), null, false);
		}
		List<Long> clothingIds = clothes.stream().map(Clothing::getId).toList();

		// 대표 사진·진행 중 거래·대여 집계를 이 묶음의 옷 id로 한 번씩만 조회한다(N+1 방지)
		Map<Long, String> thumbnails = thumbnailUrls(clothingIds);
		Map<Long, List<InProgressRental>> inProgressRentals = inProgressRentals(clothingIds);
		Map<Long, ClothingRentalSummaryRow> summaries = rentalSummaries(clothingIds);

		List<MyClothingCardResponse> content = clothes.stream()
				.map(clothing -> toCard(clothing, thumbnails.get(clothing.getId()),
						inProgressRentals.getOrDefault(clothing.getId(), List.of()), summaries.get(clothing.getId())))
				.toList();

		// 다음 묶음이 있으면 이번 묶음의 마지막 id가 다음 커서가 된다
		Long nextCursor = slice.hasNext() ? clothes.get(clothes.size() - 1).getId() : null;
		return new MyClothingListResponse(content, nextCursor, slice.hasNext());
	}

	/** 옷마다 대표 사진 URL. 사진이 없는 옷은 맵에 없다(카드에는 null). 기준은 홈 목록과 같다. */
	private Map<Long, String> thumbnailUrls(List<Long> clothingIds) {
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
	 * 옷마다 진행 중 거래(수락 이후 반납 확인 전) 기간 전부를 시작일 순으로 묶는다.
	 * 한 옷에 기간이 겹치지 않는 진행 중 거래가 여러 건 있을 수 있다(대여 파트는 기간 겹침만 막는다).
	 * TODO: #51 병합 후 상태 상수를 ClothingRentalStatuses.IN_PROGRESS로 옮긴다(12/06 결정 5).
	 */
	private Map<Long, List<InProgressRental>> inProgressRentals(List<Long> clothingIds) {
		// 쿼리가 옷 id, 시작일 순으로 주므로 묶은 목록도 시작일 순이다
		return clothingRepository.findRentalPeriods(clothingIds, ClothingManageService.IN_PROGRESS_RENTAL_STATUSES)
				.stream()
				.collect(Collectors.groupingBy(ClothingRentalPeriodRow::clothingId,
						Collectors.mapping(row -> new InProgressRental(row.startDate(), row.endDate()),
								Collectors.toList())));
	}

	/**
	 * 옷마다 수락 가능한 신청 수·가장 이른 응답 마감 시각과 가장 최근 완료 시각.
	 * now와 today는 같은 순간에서 구한다(Rental.accept도 now.toLocalDate()로 받는 날을 비교한다).
	 * 48시간은 신청 때 저장된 expires_at을 비교하므로 여기서 다시 계산하지 않는다.
	 */
	private Map<Long, ClothingRentalSummaryRow> rentalSummaries(List<Long> clothingIds) {
		LocalDateTime now = LocalDateTime.now(clock);
		return clothingRepository.summarizeRentals(clothingIds, RentalStatus.REQUESTED, RentalStatus.COMPLETED,
						now, now.toLocalDate())
				.stream()
				.collect(Collectors.toMap(ClothingRentalSummaryRow::clothingId, Function.identity()));
	}

	private static MyClothingCardResponse toCard(Clothing clothing, String thumbnailUrl,
			List<InProgressRental> inProgressRentals, ClothingRentalSummaryRow summary) {
		// 대기·완료 거래가 한 건도 없는 옷은 집계 결과가 없으므로 0과 null로 채운다
		long requestCount = summary == null || summary.acceptableRequestCount() == null
				? 0 : summary.acceptableRequestCount();
		return new MyClothingCardResponse(
				clothing.getId(),
				thumbnailUrl,
				clothing.getTitle(),
				clothing.getStatus(),
				requestCount,
				summary == null ? null : summary.earliestRequestExpiresAt(),
				inProgressRentals,
				summary == null ? null : summary.lastCompletedAt());
	}

}
