package com.keepit.rental.entity;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.LaundryBy;
import com.keepit.clothing.entity.LaundryMethod;
import com.keepit.global.entity.BaseTimeEntity;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 대여 건. applied_* 컬럼은 신청 시점의 의류 조건 스냅샷이고,
 * owner는 조회 편의를 위해 clothes.owner_id를 비정규화해 둔 값이다.
 * 상태 전이 이력은 {@link RentalStatusLog}에 남긴다.
 */
@Getter
@Entity
@Table(name = "rentals")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Rental extends BaseTimeEntity {

	/** 신청 후 옷 주인이 응답해야 하는 기한 (RENT-440). */
	public static final Duration RESPONSE_DEADLINE = Duration.ofHours(48);

	/** 거래 완료 후 서로의 연락처가 보이는 기간 (TRD-540). */
	public static final Duration CONTACT_VISIBLE_AFTER_COMPLETE = Duration.ofDays(7);

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "clothing_id", nullable = false)
	private Clothing clothing;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "owner_id", nullable = false)
	private User owner;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "borrower_id", nullable = false)
	private User borrower;

	@Column(name = "start_date", nullable = false)
	private LocalDate startDate;

	@Column(name = "end_date", nullable = false)
	private LocalDate endDate;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "trade_method", nullable = false, length = 30)
	private TradeMethod tradeMethod;

	@Column(name = "applied_rental_fee", nullable = false)
	private int appliedRentalFee;

	@Column(name = "applied_delivery_fee")
	private Integer appliedDeliveryFee;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "applied_laundry_by", nullable = false, length = 30)
	private LaundryBy appliedLaundryBy;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "applied_laundry_method", nullable = false, length = 30)
	private LaundryMethod appliedLaundryMethod;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private RentalStatus status;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "reject_reason", length = 30)
	private RejectReason rejectReason;

	@Column(name = "reject_reason_detail")
	private String rejectReasonDetail;

	@Column(name = "cancel_reason")
	private String cancelReason;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "canceled_by", length = 30)
	private ActorType canceledBy;

	@Column(name = "rules_agreed_at", nullable = false)
	private LocalDateTime rulesAgreedAt;

	@Column(name = "requested_at", nullable = false)
	private LocalDateTime requestedAt;

	@Column(name = "expires_at", nullable = false)
	private LocalDateTime expiresAt;

	@Column(name = "accepted_at")
	private LocalDateTime acceptedAt;

	@Column(name = "handed_over_at")
	private LocalDateTime handedOverAt;

	@Column(name = "received_at")
	private LocalDateTime receivedAt;

	@Column(name = "returned_at")
	private LocalDateTime returnedAt;

	@Column(name = "completed_at")
	private LocalDateTime completedAt;

	@Column(name = "phone_hidden_at")
	private LocalDateTime phoneHiddenAt;

	@Builder
	private Rental(Clothing clothing, User owner, User borrower, LocalDate startDate, LocalDate endDate,
			TradeMethod tradeMethod, int appliedRentalFee, Integer appliedDeliveryFee,
			LaundryBy appliedLaundryBy, LaundryMethod appliedLaundryMethod,
			LocalDateTime rulesAgreedAt, LocalDateTime requestedAt, LocalDateTime expiresAt) {
		this.clothing = clothing;
		this.owner = owner;
		this.borrower = borrower;
		this.startDate = startDate;
		this.endDate = endDate;
		this.tradeMethod = tradeMethod;
		this.appliedRentalFee = appliedRentalFee;
		this.appliedDeliveryFee = appliedDeliveryFee;
		this.appliedLaundryBy = appliedLaundryBy;
		this.appliedLaundryMethod = appliedLaundryMethod;
		this.rulesAgreedAt = rulesAgreedAt;
		this.requestedAt = requestedAt;
		this.expiresAt = expiresAt;
		this.status = RentalStatus.REQUESTED;
	}

	/**
	 * 대여 신청을 만든다. 신청 시점의 대여료·택배비·세탁 조건을 applied_* 로 복사해 두어,
	 * 이후 옷 주인이 조건을 바꿔도 이 신청에는 영향이 없게 한다.
	 */
	public static Rental request(Clothing clothing, User borrower, RentalPeriod period,
			TradeMethod tradeMethod, LocalDateTime now) {
		if (clothing.getStatus() != ClothingStatus.AVAILABLE || clothing.getDeletedAt() != null) {
			throw new RentalException(RentalErrorCode.CLOTHING_NOT_RENTABLE);
		}
		if (Objects.equals(clothing.getOwner().getId(), borrower.getId())) {
			throw new RentalException(RentalErrorCode.CANNOT_RENT_OWN_CLOTHING);
		}
		if (tradeMethod == TradeMethod.DELIVERY && !clothing.isDeliveryAvailable()) {
			throw new RentalException(RentalErrorCode.DELIVERY_NOT_AVAILABLE);
		}
		return Rental.builder()
				.clothing(clothing)
				.owner(clothing.getOwner())
				.borrower(borrower)
				.startDate(period.startDate())
				.endDate(period.endDate())
				.tradeMethod(tradeMethod)
				.appliedRentalFee(clothing.getRentalFee())
				.appliedDeliveryFee(tradeMethod == TradeMethod.DELIVERY ? clothing.getDeliveryFee() : null)
				.appliedLaundryBy(clothing.getLaundryBy())
				.appliedLaundryMethod(clothing.getLaundryMethod())
				.rulesAgreedAt(now)
				.requestedAt(now)
				.expiresAt(now.plus(RESPONSE_DEADLINE))
				.build();
	}

	public RentalPeriod getPeriod() {
		return new RentalPeriod(startDate, endDate);
	}

	public boolean isOwnedBy(Long userId) {
		return Objects.equals(owner.getId(), userId);
	}

	public boolean isBorrowedBy(Long userId) {
		return Objects.equals(borrower.getId(), userId);
	}

	public boolean isExpiredAt(LocalDateTime now) {
		return now.isAfter(expiresAt);
	}

	/** 신청이 처음 만들어졌을 때의 이력. */
	public RentalStatusLog createdLog() {
		return RentalStatusLog.builder()
				.rental(this)
				.fromStatus(null)
				.toStatus(RentalStatus.REQUESTED)
				.actorType(ActorType.BORROWER)
				.actor(borrower)
				.build();
	}

	/** 옷 주인이 수락한다. 48시간이 지난 신청은 자동 만료 배치가 없어도 수락할 수 없다. */
	public RentalStatusLog accept(LocalDateTime now) {
		requireStatus(RentalStatus.REQUESTED);
		if (isExpiredAt(now)) {
			throw new RentalException(RentalErrorCode.RENTAL_REQUEST_EXPIRED);
		}
		// 받는 날이 이미 지났으면 그 기간으로는 옷을 넘길 수 없다. 받는 날이 오늘이면 수락할 수 있다.
		if (startDate.isBefore(now.toLocalDate())) {
			throw new RentalException(RentalErrorCode.RENTAL_START_DATE_PASSED);
		}
		this.acceptedAt = now;
		return changeStatus(RentalStatus.ACCEPTED, ActorType.OWNER, owner, null);
	}

	/** 옷 주인이 사유를 골라 거절한다. 기타(ETC)면 직접 입력이 필요하다. */
	public RentalStatusLog reject(RejectReason reason, String detail) {
		requireStatus(RentalStatus.REQUESTED);
		if (reason == null) {
			throw new RentalException(RentalErrorCode.REJECT_REASON_REQUIRED);
		}
		if (reason == RejectReason.ETC && (detail == null || detail.isBlank())) {
			throw new RentalException(RentalErrorCode.REJECT_REASON_DETAIL_REQUIRED);
		}
		this.rejectReason = reason;
		this.rejectReasonDetail = reason == RejectReason.ETC ? detail.strip() : null;
		return changeStatus(RentalStatus.REJECTED, ActorType.OWNER, owner, null);
	}

	/**
	 * 거래를 취소한다 (RENT-450).
	 * 수락 전에는 대여자만 사유 없이 취소할 수 있고,
	 * 수락 후 전달 전에는 양쪽 모두 사유를 적어 취소할 수 있다. 옷을 넘긴 뒤에는 취소할 수 없다.
	 *
	 * @param actorType 취소하는 사람의 역할 (BORROWER 또는 OWNER)
	 * @param reason    취소 사유. 수락 후 취소에서만 필수
	 */
	public RentalStatusLog cancel(ActorType actorType, String reason) {
		// 수락 전에는 신청을 낸 대여자만 거둬들일 수 있고, 사유도 남기지 않는다.
		if (status == RentalStatus.REQUESTED) {
			if (actorType != ActorType.BORROWER) {
				throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
			}
			this.canceledBy = ActorType.BORROWER;
			return changeStatus(RentalStatus.CANCELED, ActorType.BORROWER, borrower, null);
		}

		// 수락 후에는 약속이 잡힌 뒤라 양쪽 모두 사유를 남겨야 취소할 수 있다.
		if (status == RentalStatus.ACCEPTED) {
			if (reason == null || reason.isBlank()) {
				throw new RentalException(RentalErrorCode.CANCEL_REASON_REQUIRED);
			}
			String detail = reason.strip();
			this.cancelReason = detail;
			this.canceledBy = actorType;
			return changeStatus(RentalStatus.CANCELED, actorType, actorOf(actorType), detail);
		}

		// 옷이 이미 오간 뒤(전달·수령·반납)나 끝난 거래는 취소 대신 문제 신고로 다룬다.
		throw new RentalException(RentalErrorCode.INVALID_RENTAL_STATUS);
	}

	/** 역할에 해당하는 거래 당사자. 이력의 actor로 남긴다. */
	private User actorOf(ActorType actorType) {
		return actorType == ActorType.OWNER ? owner : borrower;
	}

	/** 옷 주인이 옷을 넘겼다고 표시한다 (TRD-510). 전달 사진 확인은 RentalService가 한다. */
	public RentalStatusLog handOver(LocalDateTime now) {
		requireStatus(RentalStatus.ACCEPTED);
		this.handedOverAt = now;
		return changeStatus(RentalStatus.HANDED_OVER, ActorType.OWNER, owner, null);
	}

	/** 대여자가 옷을 받았다고 확인한다 (TRD-520). */
	public RentalStatusLog receive(LocalDateTime now) {
		requireStatus(RentalStatus.HANDED_OVER);
		this.receivedAt = now;
		return changeStatus(RentalStatus.RECEIVED, ActorType.BORROWER, borrower, null);
	}

	/** 대여자가 옷을 돌려준다 (TRD-530). return은 예약어라 메서드 이름을 returnItem으로 둔다. */
	public RentalStatusLog returnItem(LocalDateTime now) {
		requireStatus(RentalStatus.RECEIVED);
		this.returnedAt = now;
		return changeStatus(RentalStatus.RETURNED, ActorType.BORROWER, borrower, null);
	}

	/** 옷 주인이 돌려받은 옷을 확인하고 거래를 끝낸다 (TRD-540). 연락처는 완료 7일 뒤 다시 숨긴다. */
	public RentalStatusLog complete(LocalDateTime now) {
		requireStatus(RentalStatus.RETURNED);
		this.completedAt = now;
		this.phoneHiddenAt = now.plus(CONTACT_VISIBLE_AFTER_COMPLETE);
		return changeStatus(RentalStatus.COMPLETED, ActorType.OWNER, owner, null);
	}

	/** 진행 중 거래이거나, 완료 후 숨김 기한({@code phoneHiddenAt}) 전이면 연락처를 공개한다. */
	public boolean isContactVisible(LocalDateTime now) {
		// 진행 중에는 전달과 반납에 필요한 연락처를 공개한다.
		if (status.isInProgress()) {
			return true;
		}

		// 완료한 거래는 저장된 숨김 기한에 도달하기 전까지만 공개한다.
		return status == RentalStatus.COMPLETED && phoneHiddenAt != null && now.isBefore(phoneHiddenAt);
	}

	/** 지금 상태에서 다음에 할 일과 그 주체 (TRD-501). */
	public RentalNextAction nextAction() {
		return RentalNextAction.of(status);
	}

	/** 기간이 겹치는 다른 신청이 수락되어 이 신청이 무효가 된다. */
	public RentalStatusLog invalidate() {
		requireStatus(RentalStatus.REQUESTED);
		return changeStatus(RentalStatus.INVALIDATED, ActorType.SYSTEM, null, "기간이 겹치는 다른 신청이 수락됨");
	}

	/** 옷 주인이 탈퇴하면 아직 응답하지 않은 신청만 무효화한다. */
	public RentalStatusLog invalidateByUserDelete() {
		// 이미 취소되거나 거절된 신청의 종료 이력을 덮어쓰지 않는다.
		requireStatus(RentalStatus.REQUESTED);

		// 무효화 사유에는 탈퇴 사실 대신 옷을 빌릴 수 없게 됐다는 안내만 남긴다.
		return changeStatus(RentalStatus.INVALIDATED, ActorType.SYSTEM, null, "대여할 수 없는 옷으로 변경됨");
	}

	/** 응답 기한(신청 + 48시간)까지 주인이 응답하지 않아 신청이 만료된다 (RENT-440). */
	public RentalStatusLog expire() {
		requireStatus(RentalStatus.REQUESTED);
		return changeStatus(RentalStatus.EXPIRED, ActorType.SYSTEM, null, "응답 기한(48시간) 내 무응답");
	}

	private void requireStatus(RentalStatus expected) {
		if (status != expected) {
			throw new RentalException(RentalErrorCode.INVALID_RENTAL_STATUS);
		}
	}

	private RentalStatusLog changeStatus(RentalStatus to, ActorType actorType, User actor, String reason) {
		RentalStatus from = this.status;
		this.status = to;
		return RentalStatusLog.builder()
				.rental(this)
				.fromStatus(from)
				.toStatus(to)
				.actorType(actorType)
				.actor(actor)
				.reason(reason)
				.build();
	}

}
