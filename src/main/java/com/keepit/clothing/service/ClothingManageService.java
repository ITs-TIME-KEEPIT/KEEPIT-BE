package com.keepit.clothing.service;

import com.keepit.clothing.dto.ClothingIdResponse;
import com.keepit.clothing.dto.ClothingPhotoDescriptionRequest;
import com.keepit.clothing.dto.ClothingRentalStatusResponse;
import com.keepit.clothing.dto.ClothingUpdateRequest;
import com.keepit.clothing.dto.MeasurementRequest;
import com.keepit.clothing.dto.UnavailablePeriodRequest;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.clothing.exception.ClothingErrorCode;
import com.keepit.clothing.exception.ClothingException;
import com.keepit.clothing.repository.ClothingColorRepository;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.clothing.repository.ClothingRepository;
import com.keepit.clothing.repository.ClothingUnavailablePeriodRepository;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import com.keepit.image.service.FileDeletionService;
import com.keepit.region.entity.Region;
import com.keepit.region.repository.RegionRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 등록자가 자기 옷을 관리하는 기능(MYP-610). 대여 중지·재개(#49), 삭제(#52), 수정(#51).
 * 모든 기능은 OwnedClothingLoader로 옷 행을 잠그고 본인 확인을 한 뒤 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class ClothingManageService {

	private final OwnedClothingLoader ownedClothingLoader;
	private final ClothingRepository clothingRepository;
	private final ClothingColorRepository colorRepository;
	private final ClothingPhotoRepository photoRepository;
	private final ClothingUnavailablePeriodRepository unavailablePeriodRepository;
	private final RegionRepository regionRepository;
	private final ImageRepository imageRepository;
	private final FileDeletionService fileDeletionService;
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
	 * 옷 행은 삭제 시각만 기록하고 남긴다.
	 *
	 * <p>사진(#104): 거래 이력(상태와 무관하게 신청 행이 하나라도 있음)이 없으면 등록 사진 행·이미지 행을 지우고
	 * 파일은 커밋 뒤에 지운다. 이력이 있으면 거래 내역·체크포인트 비교가 계속 읽으므로 남긴다.
	 * 이력 기준은 회원 탈퇴 정리(#88)와 같다.
	 *
	 * <p>READ_COMMITTED: 옷 행 잠금을 얻은 뒤의 거래 조회가, 잠금을 기다리는 동안 커밋된 수락·신청을 반드시 보게 한다
	 * (대여 파트 수락·신청과 같은 격리 수준).
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void delete(Long userId, Long clothesId) {
		// 옷 행 잠금 + 삭제·본인 확인. 같은 옷의 신청·수락·전달 등은 이 트랜잭션이 끝날 때까지 기다린다
		Clothing clothing = ownedClothingLoader.lockOwned(userId, clothesId);

		// 수락 이후 반납 확인 전인 거래가 있으면 삭제하지 않는다
		if (clothingRepository.existsRentalInStatuses(clothing.getId(), ClothingRentalStatuses.IN_PROGRESS)) {
			throw new ClothingException(ClothingErrorCode.CLOTHING_IN_PROGRESS_RENTAL);
		}

		// 삭제 시각을 기록한다. 목록·상세에서 빠지고 새 대여 신청도 막힌다
		clothing.delete(LocalDateTime.now(clock));

		// 거래 이력이 없는 옷만 사진을 정리한다. 옷 행을 잠근 뒤라 그사이 새 신청이 생기지 않는다
		List<Long> target = List.of(clothing.getId());
		if (clothingRepository.findIdsWithRentalHistory(target).isEmpty()) {
			deletePhotos(userId, target);
		}
	}

	/**
	 * 이 옷의 등록 사진 행과 그 키의 이미지 행을 지우고, 파일 삭제 작업을 등록한다(#104).
	 * 회원의 다른 업로드(등록 중인 미연결 사진, 다른 옷 사진)는 이 옷의 사진 키로만 고르므로 건드리지 않는다.
	 */
	private void deletePhotos(Long userId, List<Long> clothingIds) {
		// 이 옷의 사진 키를 모은다. 사진이 없으면 할 일이 없다
		List<String> keys = photoRepository.findAllOfClothing(clothingIds.get(0)).stream()
				.map(ClothingPhoto::getImageKey)
				.toList();
		if (keys.isEmpty()) {
			return;
		}

		// 등록 사진 행을 먼저 지워야 아래 조회에서 이 옷의 사진이 "참조 중"으로 잡히지 않는다
		photoRepository.deleteByClothingIds(clothingIds);

		// 그 키 중 다른 곳(옷·거래 사진, 영수증)에서 쓰지 않는 이미지 행만 id 순으로 잠가 지운다
		List<Image> unused = imageRepository.findUnreferencedByKeysForUpdate(userId, keys);
		if (unused.isEmpty()) {
			return;
		}
		imageRepository.deleteAllByIdInBatch(unused.stream().map(Image::getId).toList());

		// 파일은 이 트랜잭션이 커밋된 뒤에만 지운다. 롤백되면 파일도 남는다(실패분은 재시도 스케줄러가 맡음)
		fileDeletionService.register(unused.stream().map(Image::getImageKey).toList());
	}

	/**
	 * 옷 수정(#51). 사진을 뺀 등록 필드는 전체 교체하고, 사진은 보낸 것만 설명을 바꾼다.
	 * 진행 중 거래가 있어도 수정할 수 있다(거래는 신청 때 복사한 applied_* 값을 쓴다). 대여 상태·하자 여부는 그대로다.
	 */
	@Transactional
	public ClothingIdResponse update(Long userId, Long clothesId, ClothingUpdateRequest request) {
		LocalDate today = LocalDate.now(clock);

		// 옷 행 잠금 + 삭제·본인 확인. 수정 중에 같은 옷의 대여 신청·수락이 끼어들지 못한다
		Clothing clothing = ownedClothingLoader.lockOwned(userId, clothesId);

		// 종료일이 오늘 이전인 기간은 빼고 저장한다(상세가 지난 기간도 주므로 그대로 다시 보내도 되게, 12/06 결정)
		List<UnavailablePeriodRequest> periods = request.unavailablePeriodsOrEmpty().stream()
				.filter(period -> !period.endDate().isBefore(today))
				.toList();

		// 등록과 같은 필드 규칙. 하자 설명 필수 여부는 저장된 하자 여부로 본다
		ClothingCreateValidator.validateFields(request, clothing.isHasDefect(), periods, today);

		// 바꿀 사진이 모두 이 옷의 사진인지 먼저 확인한다(아무것도 바꾸기 전에 실패하게)
		Map<Long, ClothingPhoto> photos = findPhotosToDescribe(clothing.getId(), request.photosOrEmpty());

		// 지역은 바뀔 때만 열린 지역인지 확인한다(등록 뒤 닫힌 지역을 그대로 두는 수정은 허용, 12/06 결정)
		Region region = resolveRegion(clothing, request.regionId());

		// 옷 정보 교체. 카테고리에 없는 실측·택배 불가의 택배비·하자 없음의 하자 설명은 등록과 같이 비운다
		MeasurementRequest measurement = ClothingCreateValidator.allowedMeasurement(request.category(),
				request.measurement());
		boolean deliveryAvailable = request.deliveryAvailable();
		clothing.update(region, request.title(), request.description(), request.category(),
				request.category() == ClothingCategory.ACC ? ClothingSize.FREE : request.size(),
				measurement.totalLength(), measurement.shoulderWidth(), measurement.chestWidth(),
				measurement.sleeveLength(), measurement.waistWidth(), measurement.hipWidth(),
				measurement.thighWidth(), measurement.hemWidth(),
				clothing.isHasDefect() ? request.defectDescription() : null,
				request.rentalFee(), deliveryAvailable, deliveryAvailable ? request.deliveryFee() : null,
				request.laundryBy(),
				request.laundryMethod() == null ? LaundryMethod.DRY_CLEAN : request.laundryMethod());

		// 컬러·대여 불가 기간 교체
		replaceColors(clothing, request.colors());
		replaceUnavailablePeriods(clothing, periods);

		// 보낸 사진만 설명을 바꾼다. 보내지 않은 사진의 설명은 그대로 둔다(12/06 결정)
		request.photosOrEmpty().forEach(photo -> photos.get(photo.photoId()).changeDescription(photo.descriptionOrNull()));
		return new ClothingIdResponse(clothing.getId());
	}

	/**
	 * 설명을 바꿀 사진을 photoId로 찾는다. 같은 photoId가 두 번이면 CLOTHING_400_10,
	 * 이 옷의 사진이 아니면(남의 옷·없는 id) CLOTHING_400_11(12/06 결정, 기존 코드 재사용).
	 */
	private Map<Long, ClothingPhoto> findPhotosToDescribe(Long clothingId, List<ClothingPhotoDescriptionRequest> requests) {
		// 같은 사진을 두 번 보내면 어느 설명을 쓸지 정할 수 없으므로 거절한다
		long distinct = requests.stream().map(ClothingPhotoDescriptionRequest::photoId).distinct().count();
		if (distinct != requests.size()) {
			throw new ClothingException(ClothingErrorCode.DUPLICATE_IMAGE);
		}

		// 이 옷의 사진만 대상으로 삼는다
		Map<Long, ClothingPhoto> photos = photoRepository.findAllOfClothing(clothingId).stream()
				.collect(Collectors.toMap(ClothingPhoto::getId, Function.identity()));
		boolean foreign = requests.stream().anyMatch(photo -> !photos.containsKey(photo.photoId()));
		if (foreign) {
			throw new ClothingException(ClothingErrorCode.UNUSABLE_IMAGE);
		}
		return photos;
	}

	/** 지역이 그대로면 기존 지역을 쓰고, 바뀌면 열린 지역인지 확인한다. 닫혔거나 없으면 CLOTHING_400_12. */
	private Region resolveRegion(Clothing clothing, Integer regionId) {
		// owner와 같이 region도 LAZY지만 id만 읽으므로 추가 조회가 없다
		if (clothing.getRegion().getId().equals(regionId)) {
			return clothing.getRegion();
		}
		return regionRepository.findById(regionId)
				.filter(Region::isOpen)
				.orElseThrow(() -> new ClothingException(ClothingErrorCode.REGION_NOT_SELECTABLE));
	}

	/**
	 * 컬러는 바뀐 것만 반영한다. PK가 (clothing_id, color)라서 전부 지우고 다시 넣으면
	 * Hibernate가 INSERT를 DELETE보다 먼저 실행해 남겨 둔 색이 PK 중복으로 실패한다.
	 */
	private void replaceColors(Clothing clothing, List<Color> requested) {
		Set<Color> wanted = EnumSet.copyOf(requested);
		List<ClothingColor> current = colorRepository.findAllOfClothing(clothing.getId());

		// 요청에 없는 색은 지운다
		colorRepository.deleteAll(current.stream().filter(color -> !wanted.contains(color.getColor())).toList());

		// 새로 고른 색만 추가한다
		Set<Color> kept = new HashSet<>(current.stream().map(ClothingColor::getColor).toList());
		colorRepository.saveAll(wanted.stream()
				.filter(color -> !kept.contains(color))
				.map(color -> new ClothingColor(clothing, color))
				.toList());
	}

	/** 대여 불가 기간은 전부 지우고 다시 저장한다(id가 자동 증가라 충돌 없음). */
	private void replaceUnavailablePeriods(Clothing clothing, List<UnavailablePeriodRequest> periods) {
		unavailablePeriodRepository.deleteAll(unavailablePeriodRepository.findAllOfClothing(clothing.getId()));
		unavailablePeriodRepository.saveAll(periods.stream()
				.map(period -> ClothingUnavailablePeriod.builder()
						.clothing(clothing)
						.startDate(period.startDate())
						.endDate(period.endDate())
						.build())
				.toList());
	}

}
