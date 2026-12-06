package com.keepit.clothing.dto;

import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingSize;
import com.keepit.clothing.entity.Color;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import java.util.List;

/**
 * 옷 등록·수정 요청이 함께 갖는 필드(사진·하자 여부 제외).
 * ClothingCreateValidator가 이 인터페이스로 필드 간 규칙을 검사해서, 등록과 수정이 같은 규칙을 쓴다.
 * 등록 요청 JSON 모양은 바뀌지 않는다(각 record가 같은 이름의 필드로 구현).
 */
public interface ClothingFieldsRequest {

	String title();

	String description();

	ClothingCategory category();

	ClothingSize size();

	List<Color> colors();

	MeasurementRequest measurement();

	String defectDescription();

	Integer regionId();

	Integer rentalFee();

	Boolean deliveryAvailable();

	Integer deliveryFee();

	LaundryBy laundryBy();

	LaundryMethod laundryMethod();

	List<UnavailablePeriodRequest> unavailablePeriods();

	default MeasurementRequest measurementOrEmpty() {
		return measurement() == null ? MeasurementRequest.EMPTY : measurement();
	}

	default List<UnavailablePeriodRequest> unavailablePeriodsOrEmpty() {
		return unavailablePeriods() == null ? List.of() : unavailablePeriods();
	}

}
