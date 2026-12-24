package com.keepit.rental.service;

import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 응답 기한(신청 + 48시간)이 지나도록 주인이 응답하지 않은 신청을 만료 처리한다 (RENT-440).
 *
 * <p>상태를 바꾸지 않으면 기한이 지난 신청이 목록에 계속 "신청 중"으로 남고 만료 이력도 생기지 않는다.
 * 수락 자체는 {@link Rental#accept(LocalDateTime)}가 기한을 확인해 이미 막고 있어서,
 * 이 배치는 "화면과 이력을 실제 상태에 맞추는" 역할만 한다.
 *
 * <p>만료는 건마다 따로 처리한다. 대상 id를 먼저 모은 뒤, 건마다 트랜잭션을 열어
 * {@code RentalService}와 같은 순서(옷 행 잠금 → 신청 조회)로 잠그고 상태를 다시 확인한다.
 * 잠그지 않으면 같은 신청을 동시에 취소·수락하는 트랜잭션과 서로를 못 봐서,
 * 나중에 커밋한 쪽이 앞선 상태를 덮어쓴다(취소한 거래가 만료로 바뀌는 등).
 * 잠금 순서가 기존 서비스와 같으므로 교착 위험은 늘지 않는다.
 *
 * <p>한 건이 실패해도 나머지는 계속 처리하고, 실패한 건은 다음 실행에서 다시 대상이 된다.
 *
 * <p>실행 간격 사이에 쌓인 양이 많아도 한 번에 {@link #MAX_PER_RUN}건까지만 처리하고,
 * 남은 건은 다음 실행에서 이어서 만료한다.
 */
@Slf4j
@Service
public class RentalExpiryService {

	/** 한 번 실행에서 만료할 최대 건수. 한 실행이 너무 오래 잠금을 오가지 않게 한다. */
	static final int MAX_PER_RUN = 500;

	private final RentalRepository rentalRepository;
	private final RentalStatusLogRepository statusLogRepository;
	private final RentalSupportRepository supportRepository;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;
	private final NotificationService notificationService;

	@Autowired
	public RentalExpiryService(RentalRepository rentalRepository, RentalStatusLogRepository statusLogRepository,
			RentalSupportRepository supportRepository, PlatformTransactionManager transactionManager, Clock clock,
			NotificationService notificationService) {
		this.rentalRepository = rentalRepository;
		this.statusLogRepository = statusLogRepository;
		this.supportRepository = supportRepository;
		this.clock = clock;
		this.notificationService = notificationService;

		// 잠금을 기다린 뒤 최신 커밋을 보고 판단해야 하므로, 수락·취소와 같은 격리 수준을 쓴다.
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
	}

	/**
	 * 기한이 지난 신청을 만료로 바꾸고 이력을 남긴다.
	 *
	 * @return 만료 처리한 건수
	 */
	public int expireOverdueRequests() {
		LocalDateTime now = LocalDateTime.now(clock);

		// 잠그기 전이라 여기서 읽은 상태는 그대로 믿지 않고, id만 받아 둔다.
		List<Long> overdueIds = rentalRepository.findOverdueRequestIds(
				RentalStatus.REQUESTED, now, PageRequest.of(0, MAX_PER_RUN));

		// 건마다 트랜잭션을 열어 잠금을 짧게 유지한다.
		int expiredCount = 0;
		for (Long rentalId : overdueIds) {
			// 한 건이 실패해도 반복문을 멈추지 않는다. 실패한 건은 다음 실행에서 다시 대상이 된다.
			try {
				if (Boolean.TRUE.equals(transactionTemplate.execute(status -> expireOne(rentalId, now)))) {
					expiredCount++;
				}
			} catch (RuntimeException exception) {
				log.warn("신청 만료 실패, 다음 실행에서 재시도: rentalId={}", rentalId, exception);
			}
		}
		return expiredCount;
	}

	/** 옷 행을 잠근 뒤 아직 기한이 지난 신청 상태인지 다시 확인하고 만료시킨다. */
	private boolean expireOne(Long rentalId, LocalDateTime now) {
		Long clothingId = rentalRepository.findClothingIdById(rentalId).orElse(null);
		if (clothingId == null) {
			return false;
		}

		// 같은 옷의 신청·수락·거절·취소와 한 줄로 서기 위해 옷 행을 먼저 잠근다(원칙 3).
		if (supportRepository.findClothingForUpdate(clothingId).isEmpty()) {
			return false;
		}

		// 잠금을 기다리는 사이에 수락·거절·취소된 신청은 건너뛴다.
		Rental rental = rentalRepository.findById(rentalId).orElse(null);
		if (rental == null || rental.getStatus() != RentalStatus.REQUESTED || !rental.isExpiredAt(now)) {
			return false;
		}

		// 상태 변경은 엔티티에 맡기고(원칙 1), 돌려받은 이력만 저장한다.
		statusLogRepository.save(rental.expire());

		// 잠금 아래 실제로 만료한 신청만 대여자에게 알린다.
		notificationService.notifyRental(rental.getBorrower(), rental, NotificationType.EXPIRED);
		return true;
	}

}
