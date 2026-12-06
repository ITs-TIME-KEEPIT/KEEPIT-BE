package com.keepit.clothing.dto;

import com.keepit.clothing.entity.PhotoPart;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.util.StringUtils;

/**
 * 옷에 연결할 업로드 이미지. sortOrder는 받은 값 그대로 저장한다(중복 허용, 조회 시 sort_order, id 순).
 * description은 사진별 선택 설명(최대 100자). 빈 값·공백만 있는 값은 설명 없음(null)으로 저장한다.
 */
public record ClothingPhotoRequest(
		@NotNull(message = "사진을 선택해 주세요.")
		Long imageId,

		@NotNull(message = "사진 부위를 선택해 주세요.")
		PhotoPart photoPart,

		@NotNull(message = "사진 순서가 필요합니다.")
		@Min(value = 0, message = "사진 순서가 올바르지 않습니다.")
		Integer sortOrder,

		@Size(max = 100, message = "사진 설명 길이가 올바르지 않습니다.")
		String description
) {

	/** 저장할 설명. null·""·공백만 있으면 null, 내용이 있으면 받은 값 그대로(앞뒤 공백도 유지). */
	public String descriptionOrNull() {
		return StringUtils.hasText(description) ? description : null;
	}

}
