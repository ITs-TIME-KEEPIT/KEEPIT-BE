package com.keepit.clothing.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.util.StringUtils;

/**
 * 옷 수정에서 바꿀 사진 설명. photoId는 상세 조회의 photos[].photoId(옷 사진 id)이고, 등록 때의 imageId와 다르다.
 * 빈 값·공백만 있는 값은 설명 삭제(null)로 저장한다.
 */
public record ClothingPhotoDescriptionRequest(
		@NotNull(message = "사진을 선택해 주세요.")
		Long photoId,

		@Size(max = 100, message = "사진 설명 길이가 올바르지 않습니다.")
		String description
) {

	/** 저장할 설명. null·""·공백만 있으면 null, 내용이 있으면 받은 값 그대로(등록과 같은 규칙). */
	public String descriptionOrNull() {
		return StringUtils.hasText(description) ? description : null;
	}

}
