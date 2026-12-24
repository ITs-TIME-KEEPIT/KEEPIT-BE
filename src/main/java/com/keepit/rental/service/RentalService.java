package com.keepit.rental.service;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.dto.ReceivedRentalRequestResponse;
import com.keepit.rental.dto.RentalAcceptResult;
import com.keepit.rental.dto.RentalAvailabilityResponse;
import com.keepit.rental.dto.RentalDetailResponse;
import com.keepit.holiday.PublicHolidayCalendar;
import com.keepit.rental.dto.RentalAvailabilityResponse.PublicHolidayDate;
import com.keepit.rental.dto.RentalAvailabilityResponse.UnavailableDate;
import com.keepit.rental.dto.RentalMemberDisplay;
import com.keepit.rental.dto.RentalQuoteResponse;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.RejectReason;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.rental.entity.RentalPhotoStage;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.entity.TradeMethod;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalPhotoRepository;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 대여 신청부터 수락·거절·취소, 전달·수령·반납·완료까지 (RENT-410~450, TRD-510~540).
 * 규칙 판단은 {@link Rental}(상태)과 {@link RentalSchedulePolicy}(날짜)에 맡기고,
 * 여기서는 필요한 데이터를 모으고, 권한을 확인하고, 결과와 이력을 저장한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RentalService {

	/** 일정 조회 기본 구간: 오늘부터 60일. */
	static final int DEFAULT_AVAILABILITY_DAYS = 60;
	static final int MAX_AVAILABILITY_DAYS = 92;

	private final RentalRepository rentalRepository;
	private final RentalStatusLogRepository statusLogRepository;
	private final RentalSupportRepository supportRepository;
	private final RentalPhotoRepository rentalPhotoRepository;
	private final RentalSchedulePolicy schedulePolicy;
	private final HolidayDeliveryNoticePolicy holidayDeliveryNoticePolicy;
	private final Clock clock;
	private final ImageFileStorage imageFileStorage;
	private final PublicHolidayCalendar holidayCalendar;
	private final NotificationService notificationService;

	/** 대여 가능 일정. from·to를 안 주면 오늘부터 60일. 오늘 이전은 보여주지 않는다. */
	public RentalAvailabilityResponse getAvailability(Long clothingId, LocalDate from, LocalDate to) {
		Clothing clothing = getClothing(clothingId);
		LocalDate today = LocalDate.now(clock);
		LocalDate start = (from == null || from.isBefore(today)) ? today : from;
		LocalDate end = to == null ? start.plusDays(DEFAULT_AVAILABILITY_DAYS - 1) : to;
		RentalPeriod range = new RentalPeriod(start, end);
		if (range.days() > MAX_AVAILABILITY_DAYS) {
			throw new RentalException(RentalErrorCode.AVAILABILITY_RANGE_TOO_LONG);
		}

		List<RentalPeriod> unavailablePeriods = supportRepository.findUnavailablePeriods(clothingId);
		List<Rental> reservations = findReservations(clothingId);
		List<UnavailableDate> direct = new ArrayList<>();
		List<UnavailableDate> delivery = new ArrayList<>();
		for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
			LocalDate d = day;
			schedulePolicy.unavailableReason(d, TradeMethod.DIRECT, unavailablePeriods, reservations)
					.ifPresent(reason -> direct.add(new UnavailableDate(d, reason)));
			schedulePolicy.unavailableReason(d, TradeMethod.DELIVERY, unavailablePeriods, reservations)
					.ifPresent(reason -> delivery.add(new UnavailableDate(d, reason)));
		}

		// 달력에 빨간 날로 표시할 공휴일. 신청을 막는 날이 아니라서 위 두 목록과 따로 간다
		List<PublicHolidayDate> holidays = holidayCalendar.between(start, end).entrySet().stream()
				.map(entry -> new PublicHolidayDate(entry.getKey(), entry.getValue()))
				.toList();

		boolean rentable = clothing.getStatus() == ClothingStatus.AVAILABLE && clothing.getDeletedAt() == null;
		return new RentalAvailabilityResponse(clothingId, start, end, rentable, clothing.isDeliveryAvailable(),
				RentalSchedulePolicy.MAX_RENTAL_DAYS, direct, delivery, holidays);
	}

	/** 신청 전 비용·조건 확인. 신청과 같은 검증을 거치고, 저장은 하지 않는다. */
	public RentalQuoteResponse quote(Long borrowerId, Long clothingId, RentalPeriod period, TradeMethod tradeMethod) {
		Rental draft = buildValidatedRequest(borrowerId, clothingId, period, tradeMethod);
		RentalQuoteResponse quote = RentalQuoteResponse.from(draft);

		// 택배가 연휴에 걸리면 안내를 함께 준다. 안내일 뿐이라 신청을 막지 않는다.
		// 안내를 못 가져와도 비용 확인 자체는 돌려줘야 해서 여기서 끊는다 — 안내가 빠지면
		// 화면에서 그 줄만 안 보이지만, 예외를 그대로 올리면 금액까지 못 받는다
		try {
			return holidayDeliveryNoticePolicy.noticeFor(period, tradeMethod)
					.map(quote::withHolidayNotice)
					.orElse(quote);
		} catch (RuntimeException e) {
			log.warn("연휴 택배 안내를 가져오지 못해 비용만 돌려줍니다. clothingId={}, period={}~{}",
					clothingId, period.startDate(), period.endDate(), e);
			return quote;
		}
	}

	/**
	 * 대여 신청. 같은 기간 중복 신청은 허용하고, 이미 수락된 예약과 겹치면 막는다.
	 * 수락과 같은 옷 잠금을 먼저 잡는다. 안 잡으면 "날짜 검사 ~ 저장" 사이에 다른 신청이 수락될 때
	 * 그 수락이 아직 저장 안 된 이 신청을 못 찾아 무효 처리에서 빠진다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Long request(Long borrowerId, Long clothingId, RentalPeriod period, TradeMethod tradeMethod,
			boolean rulesAgreed) {
		if (!rulesAgreed) {
			throw new RentalException(RentalErrorCode.RULES_NOT_AGREED);
		}

		// 탈퇴와 잠금 순서를 맞추기 위해 신청 대상 옷을 먼저 잠근다.
		supportRepository.findClothingForUpdate(clothingId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.CLOTHING_NOT_FOUND));
		// 신청자 행을 잠가 신청을 저장할 때까지 탈퇴가 끼어들지 못하게 한다.
		lockAndCheckParticipants(List.of(borrowerId));

		// 비용 확인과 공유하는 검증을 통과한 신청만 최초 이력과 함께 저장한다.
		Rental rental = buildValidatedRequest(borrowerId, clothingId, period, tradeMethod);
		rentalRepository.save(rental);
		statusLogRepository.save(rental.createdLog());

		// 신청 이력과 함께 옷 주인에게 도착 알림을 저장한다.
		notificationService.notifyRental(rental.getOwner(), rental, NotificationType.REQUEST_ARRIVED);
		return rental.getId();
	}

	/** 내 옷에 들어온 신청 목록. clothingId·status가 null이면 전체. */
	public List<ReceivedRentalRequestResponse> getReceivedRequests(Long ownerId, Long clothingId,
			RentalStatus status) {
		return rentalRepository.findReceivedRequests(ownerId, clothingId, status).stream()
				.map(ReceivedRentalRequestResponse::from)
				.toList();
	}

	/**
	 * 옷 주인이 수락한다.
	 * 1) 옷 행을 잠그고 신청을 최신 상태로 읽는다({@link #lockClothingAndGetRental}).
	 * 2) 잠근 뒤 수락된 예약과 겹치는지 다시 본다(신청 때 비어 있던 날이 그사이 찼을 수 있다).
	 * 3) 이 예약과 함께 잡힐 수 없는 다른 신청은 무효(INVALIDATED)로 만든다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public RentalAcceptResult accept(Long ownerId, Long rentalId) {
		// 권한이 없는 요청에는 참여자의 탈퇴 여부를 노출하지 않는다.
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isOwnedBy(ownerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}

		// 수락이나 다른 신청의 무효 처리 전에 두 참여자의 최신 상태를 잠금 안에서 확인한다.
		lockAndCheckParticipants(List.of(ownerId, rental.getBorrower().getId()));
		Long clothingId = rental.getClothing().getId();

		if (schedulePolicy.isReserved(rental.getPeriod(), rental.getTradeMethod(), findReservations(clothingId))) {
			throw new RentalException(RentalErrorCode.RENTAL_PERIOD_ALREADY_RESERVED);
		}

		List<RentalStatusLog> logs = new ArrayList<>();
		logs.add(rental.accept(LocalDateTime.now(clock)));

		List<Rental> invalidatedRentals = new ArrayList<>();
		for (Rental other : rentalRepository.findAllByClothingIdAndStatusIn(clothingId,
				EnumSet.of(RentalStatus.REQUESTED))) {
			if (other.getId().equals(rental.getId())) {
				continue;
			}
			if (schedulePolicy.conflicts(rental.getPeriod(), rental.getTradeMethod(),
					other.getPeriod(), other.getTradeMethod())) {
				logs.add(other.invalidate());
				invalidatedRentals.add(other);
			}
		}
		statusLogRepository.saveAll(logs);

		// 수락한 대여자에게 알리고 무효화된 신청마다 해당 대여자와 신청 ID를 사용한다.
		notificationService.notifyRental(rental.getBorrower(), rental, NotificationType.ACCEPTED);
		for (Rental invalidated : invalidatedRentals) {
			notificationService.notifyRental(invalidated.getBorrower(), invalidated, NotificationType.INVALIDATED);
		}
		return new RentalAcceptResult(rental.getId(), invalidatedRentals.stream().map(Rental::getId).toList());
	}

	/** 옷 주인이 사유를 골라 거절한다. 같은 옷의 수락과 겹치지 않게 수락과 같은 순서로 잠근다. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void reject(Long ownerId, Long rentalId, RejectReason reason, String reasonDetail) {
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isOwnedBy(ownerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}
		statusLogRepository.save(rental.reject(reason, reasonDetail));

		// 신청을 거절한 이력과 함께 신청자에게 거절 알림을 저장한다.
		notificationService.notifyRental(rental.getBorrower(), rental, NotificationType.REJECTED);
	}

	/**
	 * 거래를 취소한다 (RENT-450). 수락 전에는 신청자만 사유 없이, 수락 후 전달 전에는 양쪽이 사유를 적어 취소한다.
	 * 주인의 수락과 동시에 들어와도 한쪽만 반영되게 수락과 같은 순서로 잠근다.
	 * 수락된 거래가 취소되면 상태가 예약 상태에서 빠지므로 그 기간은 다시 신청할 수 있게 된다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void cancel(Long userId, Long rentalId, String reason) {
		Rental rental = lockClothingAndGetRental(rentalId);
		ActorType actorType = actorTypeOf(rental, userId);
		statusLogRepository.save(rental.cancel(actorType, reason));

		// 취소한 역할을 기준으로 거래 상대방에게만 알린다.
		User recipient = actorType == ActorType.BORROWER ? rental.getOwner() : rental.getBorrower();
		notificationService.notifyRental(recipient, rental, NotificationType.CANCELED);
	}

	/** 옷 주인이 옷을 넘겼다고 표시한다 (TRD-510). 전달 직전 사진(전면·후면·라벨)이 있어야 한다. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void handOver(Long ownerId, Long rentalId) {
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isOwnedBy(ownerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}
		RentalStatusLog log = rental.handOver(LocalDateTime.now(clock));
		requireCheckpointPhotos(rentalId, RentalPhotoStage.HANDOVER);
		statusLogRepository.save(log);
	}

	/** 대여자가 옷을 받았다고 확인한다 (TRD-520). 수령 사진(전면·후면·라벨)이 있어야 한다. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void receive(Long borrowerId, Long rentalId) {
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isBorrowedBy(borrowerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}
		RentalStatusLog log = rental.receive(LocalDateTime.now(clock));
		requireCheckpointPhotos(rentalId, RentalPhotoStage.RECEIVE);
		statusLogRepository.save(log);
	}

	/**
	 * 대여자가 옷을 돌려준다 (TRD-530). 반납 사진(전면·후면·라벨)이 있어야 한다.
	 * 대여자가 세탁하는 거래도 반납 사진 한 번이 곧 세탁 후 사진이다(Figma 기준).
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void returnItem(Long borrowerId, Long rentalId) {
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isBorrowedBy(borrowerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}
		RentalStatusLog log = rental.returnItem(LocalDateTime.now(clock));
		requireCheckpointPhotos(rentalId, RentalPhotoStage.RETURN);
		statusLogRepository.save(log);
	}

	/** 옷 주인이 반납을 확인하고 거래를 끝낸다 (TRD-540). */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public void complete(Long ownerId, Long rentalId) {
		Rental rental = lockClothingAndGetRental(rentalId);
		if (!rental.isOwnedBy(ownerId)) {
			throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
		}
		statusLogRepository.save(rental.complete(LocalDateTime.now(clock)));
	}

	/** 거래 상세 (TRD-501). 거래 당사자(주인·대여자)만 볼 수 있다. */
	public RentalDetailResponse getDetail(Long userId, Long rentalId) {
		// 상대 정보를 읽기 전에 거래를 찾고 조회자의 역할과 권한을 확인한다.
		Rental rental = getRental(rentalId);
		ActorType viewerRole = actorTypeOf(rental, userId);

		// 조회자의 역할에 맞춰 응답에 담을 상대 회원을 고른다.
		User counterpart = viewerRole == ActorType.OWNER ? rental.getBorrower() : rental.getOwner();

		// 공개 시점과 탈퇴 여부를 확인하고 내용이 있는 번호를 원문으로 제공한다.
		String phone = RentalMemberDisplay.phone(counterpart);
		boolean canShowPhone = rental.isContactVisible(LocalDateTime.now(clock)) && StringUtils.hasText(phone);
		String counterpartPhone = canShowPhone ? phone : null;

		// 상대 카드에 쓰는 사진 URL은 번호 공개 여부와 별개로 채운다.
		String counterpartProfileImageUrl = profileImageUrl(counterpart);
		return RentalDetailResponse.of(rental, viewerRole, counterpartPhone, counterpartProfileImageUrl);
	}

	/** 이 거래에서 사용자의 역할(주인·대여자). 당사자가 아니면 권한 오류를 낸다. */
	private ActorType actorTypeOf(Rental rental, Long userId) {
		if (rental.isOwnedBy(userId)) {
			return ActorType.OWNER;
		}
		if (rental.isBorrowedBy(userId)) {
			return ActorType.BORROWER;
		}
		throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
	}

	private String profileImageUrl(User user) {
		// 탈퇴 회원이거나 사진 키가 비어 있으면 URL을 발급하지 않는다.
		String key = RentalMemberDisplay.profileImageKey(user);
		return StringUtils.hasText(key) ? imageFileStorage.getUrl(key) : null;
	}

	/**
	 * 이 단계 사진이 다 올라와 있는지 본다. 상태를 먼저 바꾼 뒤 부르므로, 단계가 틀리면 상태 오류가 먼저 난다.
	 * 여기서 예외가 나면 트랜잭션이 롤백되어 바뀐 상태도 저장되지 않는다.
	 */
	private void requireCheckpointPhotos(Long rentalId, RentalPhotoStage stage) {
		if (!CheckpointPhotoPolicy.isComplete(rentalPhotoRepository.findPartsOfStage(rentalId, stage))) {
			throw new RentalException(RentalErrorCode.CHECKPOINT_PHOTO_REQUIRED);
		}
	}

	private void lockAndCheckParticipants(List<Long> userIds) {
		// 거래를 변경하는 동안 탈퇴할 수 없도록 참여자 행을 ID 순으로 잠근다.
		Map<Long, UserStatus> statuses = supportRepository.lockUserStatuses(userIds);
		// 요청한 회원이 한 명이라도 없으면 거래 참여자를 확인할 수 없다.
		if (!statuses.keySet().containsAll(userIds)) {
			throw new RentalException(RentalErrorCode.USER_NOT_FOUND);
		}
		// 탈퇴한 쪽을 밝히지 않고 신청과 수락을 모두 거절한다.
		if (statuses.containsValue(UserStatus.DELETED)) {
			throw new RentalException(RentalErrorCode.RENTAL_PARTICIPANT_DELETED);
		}
	}

	/** 신청 객체를 만들고 날짜 규칙까지 검증한다. 신청과 비용 확인이 같이 쓴다. */
	private Rental buildValidatedRequest(Long borrowerId, Long clothingId, RentalPeriod period,
			TradeMethod tradeMethod) {
		User borrower = supportRepository.findUser(borrowerId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.USER_NOT_FOUND));
		Clothing clothing = getClothing(clothingId);
		Rental rental = Rental.request(clothing, borrower, period, tradeMethod, LocalDateTime.now(clock));
		schedulePolicy.validateRequest(period, tradeMethod, LocalDate.now(clock),
				supportRepository.findUnavailablePeriods(clothingId), findReservations(clothingId));
		return rental;
	}

	/**
	 * 신청의 상태를 바꾸기 전에 부른다. 순서가 중요하다.
	 * 1) 옷 id만 조회한다(신청 엔티티는 아직 읽지 않는다).
	 * 2) 옷 행을 SELECT ... FOR UPDATE로 잠근다. 같은 옷의 다른 수락·거절·취소는 여기서 기다린다.
	 * 3) 잠금을 얻은 뒤에 신청을 읽는다. READ COMMITTED라 앞 트랜잭션이 커밋한 최신 상태가 보인다.
	 * 잠금 전에 신청을 읽어 두면(또는 REPEATABLE READ의 스냅샷을 보면) 이미 무효가 된 신청을
	 * 수락으로 덮어쓰는 문제가 생긴다 — RentalAcceptConcurrencyTest가 이 경우를 확인한다.
	 */
	private Rental lockClothingAndGetRental(Long rentalId) {
		Long clothingId = rentalRepository.findClothingIdById(rentalId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.RENTAL_NOT_FOUND));
		supportRepository.findClothingForUpdate(clothingId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.CLOTHING_NOT_FOUND));
		return getRental(rentalId);
	}

	private List<Rental> findReservations(Long clothingId) {
		return rentalRepository.findAllByClothingIdAndStatusIn(clothingId, RentalSchedulePolicy.RESERVED_STATUSES);
	}

	private Rental getRental(Long rentalId) {
		return rentalRepository.findById(rentalId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.RENTAL_NOT_FOUND));
	}

	private Clothing getClothing(Long clothingId) {
		return supportRepository.findClothing(clothingId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.CLOTHING_NOT_FOUND));
	}

}
