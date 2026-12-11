package com.keepit.clothing.service;

import com.keepit.clothing.dto.ClothingCardResponse;
import com.keepit.clothing.dto.ClothingCountResponse;
import com.keepit.clothing.dto.ClothingDetailResponse;
import com.keepit.clothing.dto.ClothingListResponse;
import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.dto.RegionResponse;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.clothing.repository.ClothingColorRepository;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.repository.ClothingSearchSpecs;
import com.keepit.clothing.repository.ClothingUnavailablePeriodRepository;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.global.s3.FileUploader;
import com.keepit.user.entity.User;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 옷 목록·상세 조회 (API 13·14번). 이미지는 key가 아니라 FileUploader.getUrl로 만든 URL로 응답한다(응답마다 새로 발급).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ClothingQueryService {

	public static final int DEFAULT_PAGE_SIZE = 20;
	public static final int MAX_PAGE_SIZE = 50;

	/** 대표 사진 부위 (임시: 전면 사진 중 sort_order가 가장 작은 것, 프론트 합의 필요). 내 옷 목록도 같은 기준을 쓴다. */
	static final PhotoPart THUMBNAIL_PART = PhotoPart.FRONT;

	private final ClothingRepository clothingRepository;
	private final ClothingPhotoRepository photoRepository;
	private final ClothingColorRepository colorRepository;
	private final ClothingUnavailablePeriodRepository unavailablePeriodRepository;
	private final FileUploader fileUploader;
	private final Clock clock;

	/**
	 * 대여 가능(AVAILABLE)·미삭제 옷 중 조건에 맞는 옷을 최신 등록순(id 내림차순)으로 size개씩 준다(커서 방식).
	 * cursor는 앞 묶음에서 받은 nextCursor이고, 없으면 처음부터. 쿼리는 옷+지역 1번, 대표 사진 1번(빈 묶음이면 1번).
	 * 전체 개수는 세지 않는다(count가 같은 조건으로 따로 센다).
	 */
	public ClothingListResponse getList(ClothingSearchCondition condition, Long cursor, int size) {
		validateNotPast(condition);

		// 개수와 같은 조건에 커서·지역 함께 가져오기를 더해 id 내림차순으로 size개 가져온다(Slice가 하나 더 읽어 다음 묶음 여부를 판단).
		// 정렬은 Pageable에 담는다(slice(Pageable)은 Pageable의 정렬을 쓴다)
		Specification<Clothing> spec = ClothingSearchSpecs.matching(condition, ClothingRentalStatuses.IN_PROGRESS)
				.and(ClothingSearchSpecs.idLessThan(cursor))
				.and(ClothingSearchSpecs.fetchRegion());
		Slice<Clothing> slice = clothingRepository.findBy(spec,
				query -> query.slice(PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "id"))));
		List<Clothing> clothes = slice.getContent();

		// 대표 사진은 한 번의 IN 조회로 모아 카드에 붙인다
		Map<Long, String> thumbnails = thumbnailUrls(clothes);
		List<ClothingCardResponse> content = clothes.stream()
				.map(clothing -> toCard(clothing, thumbnails.get(clothing.getId())))
				.toList();

		// 다음 묶음이 있으면 이번 묶음의 마지막 id가 다음 커서가 된다
		Long nextCursor = slice.hasNext() ? clothes.get(clothes.size() - 1).getId() : null;
		return new ClothingListResponse(content, nextCursor, slice.hasNext());
	}

	/**
	 * 목록과 같은 조건에 맞는 옷 개수(필터 시트 "N개 옷 보기", 검색 결과 개수). 쿼리는 count 1번.
	 */
	public ClothingCountResponse count(ClothingSearchCondition condition) {
		validateNotPast(condition);

		// 목록과 같은 조건만 쓰고 커서·지역 함께 가져오기는 붙이지 않는다
		return new ClothingCountResponse(clothingRepository.count(
				ClothingSearchSpecs.matching(condition, ClothingRentalStatuses.IN_PROGRESS)));
	}

	/** 날짜 필터의 시작일이 오늘(KST) 이전이면 파라미터 오류. 오늘은 허용한다(신청 규칙과 같음). */
	private void validateNotPast(ClothingSearchCondition condition) {
		if (condition.hasDateRange() && condition.startDate().isBefore(LocalDate.now(clock))) {
			throw new BaseException(ErrorResponseCode.INVALID_HTTP_MESSAGE_PARAMETER);
		}
	}

	/**
	 * 옷 상세. 대여 중지 옷도 주고, 없거나 삭제된 옷이면 CLOTHING_404_1.
	 * 쿼리는 옷+지역+등록자 1번, 사진·컬러·대여 불가 기간 각 1번.
	 */
	public ClothingDetailResponse getDetail(Long clothesId) {
		Clothing clothing = clothingRepository.findDetail(clothesId)
				.orElseThrow(() -> new ClothingException(ClothingErrorCode.CLOTHING_NOT_FOUND));
		Long id = clothing.getId();

		// 사진: 옷 사진 id·설명과 함께 key를 접근 URL로 바꿔 내려준다
		List<ClothingDetailResponse.Photo> photos = photoRepository.findAllOfClothing(id).stream()
				.map(photo -> new ClothingDetailResponse.Photo(photo.getId(), photo.getPhotoPart(),
						photo.getSortOrder(), fileUploader.getUrl(photo.getImageKey()), photo.getDescription(),
						photo.getServerReceivedAt()))
				.toList();
		// 컬러: 피그마 팔레트 순서(= Color enum 선언 순서)로 정렬한다. DB의 이름순 정렬은 쓰지 않는다
		List<Color> colors = colorRepository.findAllOfClothing(id).stream()
				.map(ClothingColor::getColor)
				.sorted()
				.toList();
		List<ClothingDetailResponse.UnavailablePeriod> periods = unavailablePeriodRepository.findAllOfClothing(id)
				.stream()
				.map(period -> new ClothingDetailResponse.UnavailablePeriod(period.getStartDate(), period.getEndDate()))
				.toList();

		return new ClothingDetailResponse(
				id,
				clothing.getStatus(),
				clothing.getTitle(),
				clothing.getDescription(),
				clothing.getCategory(),
				clothing.getSize(),
				new ClothingDetailResponse.Measurement(clothing.getTotalLength(), clothing.getShoulderWidth(),
						clothing.getChestWidth(), clothing.getSleeveLength(), clothing.getWaistWidth(),
						clothing.getHipWidth(), clothing.getThighWidth(), clothing.getHemWidth()),
				colors,
				clothing.isHasDefect(),
				clothing.getDefectDescription(),
				RegionResponse.from(clothing.getRegion()),
				clothing.getRentalFee(),
				clothing.isDeliveryAvailable(),
				clothing.getDeliveryFee(),
				clothing.getLaundryBy(),
				clothing.getLaundryMethod(),
				periods,
				photos,
				toOwner(clothing.getOwner()),
				clothing.getCreatedAt());
	}

	private ClothingDetailResponse.Owner toOwner(User owner) {
		return new ClothingDetailResponse.Owner(owner.getId(), owner.getNickname(), profileImageUrl(owner));
	}

	/**
	 * TODO: 프로필 사진 URL 생성 방식은 1번 가입·수정 API와 공용 업로더가 확정된 뒤 맞춘다.
	 * 지금은 profile_image_key를 옷 사진과 같은 저장소 key로 보고 FileUploader.getUrl로 바꾼다(임시).
	 * 1번이 카카오 프로필 이미지 주소를 그대로 저장하기로 하면 변환하지 않고 그대로 내려야 한다.
	 */
	private String profileImageUrl(User owner) {
		String key = owner.getProfileImageKey();
		return StringUtils.hasText(key) ? fileUploader.getUrl(key) : null;
	}

	private Map<Long, String> thumbnailUrls(List<Clothing> clothes) {
		if (clothes.isEmpty()) {
			return Map.of();
		}
		List<Long> clothingIds = clothes.stream().map(Clothing::getId).toList();
		Map<Long, String> urls = new HashMap<>();
		// 옷마다 sort_order, id 순으로 정렬돼 오므로 처음 나온 사진이 대표 사진이다
		for (ClothingPhoto photo : photoRepository.findByClothingIdsAndPart(clothingIds, THUMBNAIL_PART)) {
			urls.putIfAbsent(photo.getClothing().getId(), photo.getImageKey());
		}
		urls.replaceAll((clothingId, key) -> fileUploader.getUrl(key));
		return urls;
	}

	private static ClothingCardResponse toCard(Clothing clothing, String thumbnailUrl) {
		return new ClothingCardResponse(
				clothing.getId(),
				thumbnailUrl,
				clothing.getTitle(),
				clothing.getCategory(),
				clothing.getSize(),
				RegionResponse.from(clothing.getRegion()),
				clothing.getRentalFee(),
				clothing.getLaundryBy(),
				clothing.isDeliveryAvailable(),
				clothing.getCreatedAt());
	}

}
