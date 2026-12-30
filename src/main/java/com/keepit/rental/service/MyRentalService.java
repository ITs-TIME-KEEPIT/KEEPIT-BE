package com.keepit.rental.service;

import com.keepit.clothing.entity.ClothingPhoto;
import com.keepit.clothing.entity.PhotoPart;
import com.keepit.clothing.repository.ClothingPhotoRepository;
import com.keepit.global.s3.FileUploader;
import com.keepit.rental.dto.MyRentalListResponse;
import com.keepit.rental.dto.MyRentalResponse;
import com.keepit.rental.dto.MyRentalRole;
import com.keepit.rental.dto.MyRentalTabsResponse;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 마이페이지 내 거래 내역 (MYP-601). 빌린 옷 / 빌려준 옷 탭별로 모든 상태의 거래를 최신 신청순으로 준다.
 *
 * <p>화면에 처음 들어올 때는 탭을 지정하지 않고 불러 두 탭의 첫 묶음을 한 번에 받고, 한 탭에서 스크롤을
 * 내릴 때는 그 탭과 커서만 보내 그 탭만 받는다. 보고 있지 않은 탭을 다시 읽을 이유가 없어서다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MyRentalService {

	/** 한 번에 주는 기본 개수. 프론트와 맞춘 값이다. */
	public static final int DEFAULT_PAGE_SIZE = 20;

	/** 한 번에 주는 최대 개수. 옷 목록·알림 목록과 같은 상한을 쓴다. */
	public static final int MAX_PAGE_SIZE = 50;

	private final RentalRepository rentalRepository;
	private final ClothingPhotoRepository clothingPhotoRepository;
	private final FileUploader fileUploader;

	public MyRentalTabsResponse getMyRentals(Long userId, MyRentalRole role, Long cursor, int size) {
		// 커서는 탭마다 따로 움직인다. 탭 없이 온 커서는 어느 탭 것인지 알 수 없고,
		// 그렇다고 첫 묶음을 다시 주면 화면이 같은 자리를 맴돌게 된다.
		if (role == null && cursor != null) {
			throw new RentalException(RentalErrorCode.MY_RENTAL_ROLE_REQUIRED);
		}

		Pageable pageable = PageRequest.ofSize(size);

		// 탭을 지정했으면 그 탭만 읽는다(스크롤로 더 받는 경우).
		if (role != null) {
			Slice<Rental> slice = readPage(userId, role, cursor, pageable);
			MyRentalListResponse page = toPage(slice, role, thumbnailUrls(slice.getContent()));
			return MyRentalTabsResponse.of(role, page);
		}

		// 탭을 지정하지 않았으면 두 탭의 첫 묶음을 함께 준다(화면에 처음 들어온 경우).
		Slice<Rental> borrowed = rentalRepository.findBorrowedFirstPage(userId, pageable);
		Slice<Rental> lent = rentalRepository.findLentFirstPage(userId, pageable);

		// 대표 사진은 두 탭의 옷을 합쳐 한 번에 찾는다. 탭마다 따로 찾으면 쿼리가 두 번 나간다.
		List<Rental> both = Stream.concat(borrowed.getContent().stream(), lent.getContent().stream()).toList();
		Map<Long, String> thumbnails = thumbnailUrls(both);

		return new MyRentalTabsResponse(
				toPage(borrowed, MyRentalRole.BORROWER, thumbnails),
				toPage(lent, MyRentalRole.OWNER, thumbnails));
	}

	/** 탭과 커서에 맞는 거래 한 묶음. 커서가 없으면 맨 앞부터 읽는다. */
	private Slice<Rental> readPage(Long userId, MyRentalRole role, Long cursor, Pageable pageable) {
		if (role == MyRentalRole.BORROWER) {
			return cursor == null
					? rentalRepository.findBorrowedFirstPage(userId, pageable)
					: rentalRepository.findBorrowedAfterCursor(userId, cursor, pageable);
		}
		return cursor == null
				? rentalRepository.findLentFirstPage(userId, pageable)
				: rentalRepository.findLentAfterCursor(userId, cursor, pageable);
	}

	/** 묶음을 카드 목록으로 바꾼다. 다음 묶음이 있을 때만 마지막 거래 id를 커서로 붙인다. */
	private MyRentalListResponse toPage(Slice<Rental> slice, MyRentalRole role, Map<Long, String> thumbnails) {
		List<MyRentalResponse> content = slice.getContent().stream()
				.map(rental -> MyRentalResponse.of(rental, role, thumbnails.get(rental.getClothing().getId())))
				.toList();
		Long nextCursor = slice.hasNext() ? content.get(content.size() - 1).rentalId() : null;
		return new MyRentalListResponse(content, nextCursor, slice.hasNext());
	}

	/** 옷 id → 대표 사진 URL. 전면 사진이 sortOrder 순으로 오므로 옷마다 첫 장만 쓴다. */
	private Map<Long, String> thumbnailUrls(List<Rental> rentals) {
		// 거래가 없으면 찾을 옷도 없다.
		if (rentals.isEmpty()) {
			return Map.of();
		}

		List<Long> clothingIds = rentals.stream().map(r -> r.getClothing().getId()).distinct().toList();
		Map<Long, String> keys = new HashMap<>();
		for (ClothingPhoto photo : clothingPhotoRepository.findByClothingIdsAndPart(clothingIds, PhotoPart.FRONT)) {
			keys.putIfAbsent(photo.getClothing().getId(), photo.getImageKey());
		}
		keys.replaceAll((clothingId, key) -> fileUploader.getUrl(key));
		return keys;
	}

}
