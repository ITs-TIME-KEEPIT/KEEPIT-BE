package com.keepit.clothing.entity;

import com.keepit.global.entity.BaseTimeEntity;
import com.keepit.region.entity.Region;
import com.keepit.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 대여 등록 의류. 실측 치수(cm)는 카테고리에 따라 일부만 입력되므로 nullable.
 * 삭제는 deleted_at으로 soft delete.
 */
@Getter
@Entity
@Table(name = "clothes")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Clothing extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "owner_id", nullable = false)
	private User owner;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "region_id", nullable = false)
	private Region region;

	@Column(nullable = false, length = 30)
	private String title;

	@Column(length = 500)
	private String description;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private ClothingCategory category;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private ClothingSize size;

	@Column(name = "total_length", precision = 5, scale = 1)
	private BigDecimal totalLength;

	@Column(name = "shoulder_width", precision = 5, scale = 1)
	private BigDecimal shoulderWidth;

	@Column(name = "chest_width", precision = 5, scale = 1)
	private BigDecimal chestWidth;

	@Column(name = "sleeve_length", precision = 5, scale = 1)
	private BigDecimal sleeveLength;

	@Column(name = "waist_width", precision = 5, scale = 1)
	private BigDecimal waistWidth;

	@Column(name = "hip_width", precision = 5, scale = 1)
	private BigDecimal hipWidth;

	@Column(name = "thigh_width", precision = 5, scale = 1)
	private BigDecimal thighWidth;

	@Column(name = "hem_width", precision = 5, scale = 1)
	private BigDecimal hemWidth;

	@Column(name = "has_defect", nullable = false)
	private boolean hasDefect;

	@Column(name = "defect_description", columnDefinition = "TEXT")
	private String defectDescription;

	@Column(name = "rental_fee", nullable = false)
	private int rentalFee;

	@Column(name = "delivery_available", nullable = false)
	private boolean deliveryAvailable;

	@Column(name = "delivery_fee")
	private Integer deliveryFee;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "laundry_by", nullable = false, length = 30)
	private LaundryBy laundryBy;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "laundry_method", nullable = false, length = 30)
	private LaundryMethod laundryMethod;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private ClothingStatus status;

	@Column(name = "deleted_at")
	private LocalDateTime deletedAt;

	@Builder
	private Clothing(User owner, Region region, String title, String description,
			ClothingCategory category, ClothingSize size,
			BigDecimal totalLength, BigDecimal shoulderWidth, BigDecimal chestWidth, BigDecimal sleeveLength,
			BigDecimal waistWidth, BigDecimal hipWidth, BigDecimal thighWidth, BigDecimal hemWidth,
			boolean hasDefect, String defectDescription, int rentalFee,
			boolean deliveryAvailable, Integer deliveryFee,
			LaundryBy laundryBy, LaundryMethod laundryMethod) {
		this.owner = owner;
		this.region = region;
		this.title = title;
		this.description = description;
		this.category = category;
		this.size = size;
		this.totalLength = totalLength;
		this.shoulderWidth = shoulderWidth;
		this.chestWidth = chestWidth;
		this.sleeveLength = sleeveLength;
		this.waistWidth = waistWidth;
		this.hipWidth = hipWidth;
		this.thighWidth = thighWidth;
		this.hemWidth = hemWidth;
		this.hasDefect = hasDefect;
		this.defectDescription = defectDescription;
		this.rentalFee = rentalFee;
		this.deliveryAvailable = deliveryAvailable;
		this.deliveryFee = deliveryFee;
		this.laundryBy = laundryBy;
		this.laundryMethod = laundryMethod;
		this.status = ClothingStatus.AVAILABLE;
	}

	/**
	 * 옷 정보를 수정한다(사진·하자 여부·대여 상태·등록자는 그대로). 값은 서비스가 검증·정리한 뒤 넘긴다
	 * (카테고리에 없는 실측은 null, 잡화는 FREE, 택배 불가면 택배비 null, 하자 없음이면 하자 설명 null).
	 */
	public void update(Region region, String title, String description, ClothingCategory category, ClothingSize size,
			BigDecimal totalLength, BigDecimal shoulderWidth, BigDecimal chestWidth, BigDecimal sleeveLength,
			BigDecimal waistWidth, BigDecimal hipWidth, BigDecimal thighWidth, BigDecimal hemWidth,
			String defectDescription, int rentalFee, boolean deliveryAvailable, Integer deliveryFee,
			LaundryBy laundryBy, LaundryMethod laundryMethod) {
		this.region = region;
		this.title = title;
		this.description = description;
		this.category = category;
		this.size = size;
		this.totalLength = totalLength;
		this.shoulderWidth = shoulderWidth;
		this.chestWidth = chestWidth;
		this.sleeveLength = sleeveLength;
		this.waistWidth = waistWidth;
		this.hipWidth = hipWidth;
		this.thighWidth = thighWidth;
		this.hemWidth = hemWidth;
		this.defectDescription = defectDescription;
		this.rentalFee = rentalFee;
		this.deliveryAvailable = deliveryAvailable;
		this.deliveryFee = deliveryFee;
		this.laundryBy = laundryBy;
		this.laundryMethod = laundryMethod;
	}

	/** 대여 상태를 바꾼다(대여 중지·재개). 이미 같은 상태면 그대로 둔다. */
	public void changeStatus(ClothingStatus status) {
		this.status = status;
	}

	/** 삭제(soft delete)한다. 행·사진·이미지는 남겨 두어 거래 내역과 체크포인트 비교가 계속 읽을 수 있게 한다. */
	public void delete(LocalDateTime now) {
		this.deletedAt = now;
	}

	/** 삭제(soft delete)된 옷인지. */
	public boolean isDeleted() {
		return deletedAt != null;
	}

}
