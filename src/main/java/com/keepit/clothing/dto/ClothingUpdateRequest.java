package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 옷 수정 요청 (API 19번, MYP-610). 사진을 뺀 등록 필드는 전체 교체하고, 사진은 설명만 바꾼다.
 * 단일 필드 규칙(문구 포함)은 등록 요청(ClothingCreateRequest)과 같고, 필드 간 규칙은 ClothingCreateValidator.validateFields.
 * <ul>
 *   <li>하자 여부(hasDefect)는 받지 않는다(바꿀 수 없음, 보내도 무시). 하자 설명은 하자 있음인 옷만 저장한다.</li>
 *   <li>photos는 설명을 바꿀 사진만 보낸다. 보내지 않은 사진의 설명은 그대로 둔다(생략·빈 목록 허용).</li>
 *   <li>종료일이 오늘 이전인 대여 불가 기간은 서버가 빼고 저장한다(상세를 그대로 다시 보내도 되게).</li>
 * </ul>
 */
public record ClothingUpdateRequest(
		@NotBlank(message = "제목을 입력해 주세요.")
		@Size(min = 2, max = 30, message = "제목 길이가 올바르지 않습니다.")
		String title,

		@Size(max = 500, message = "설명 길이가 올바르지 않습니다.")
		String description,

		@NotNull(message = "카테고리를 선택해 주세요.")
		ClothingCategory category,

		/* 잡화(ACC)는 보내지 않아도 FREE로 저장한다. */
		ClothingSize size,

		@NotNull(message = "컬러를 선택해 주세요.")
		@Size(min = 1, max = 2, message = "컬러 개수가 올바르지 않습니다.")
		List<@NotNull(message = "컬러를 선택해 주세요.") Color> colors,

		@Valid
		MeasurementRequest measurement,

		@Size(max = 500, message = "하자 설명 길이가 올바르지 않습니다.")
		String defectDescription,

		@NotNull(message = "거래 지역을 선택해 주세요.")
		Integer regionId,

		@NotNull(message = "대여료를 입력해 주세요.")
		@Min(value = 1, message = "대여료가 올바르지 않습니다.")
		Integer rentalFee,

		@NotNull(message = "택배 거래 허용 여부를 선택해 주세요.")
		Boolean deliveryAvailable,

		/* 택배 가능이면 필수(0 이상), 택배 불가면 무시하고 NULL로 저장한다. */
		Integer deliveryFee,

		@NotNull(message = "세탁 주체를 선택해 주세요.")
		LaundryBy laundryBy,

		/* 보내지 않으면 DRY_CLEAN으로 저장한다. */
		LaundryMethod laundryMethod,

		@Valid
		List<@NotNull(message = "대여 불가 기간이 올바르지 않습니다.") UnavailablePeriodRequest> unavailablePeriods,

		@Valid
		List<@NotNull(message = "사진을 선택해 주세요.") ClothingPhotoDescriptionRequest> photos
) implements ClothingFieldsRequest {

	public List<ClothingPhotoDescriptionRequest> photosOrEmpty() {
		return photos == null ? List.of() : photos;
	}

}
