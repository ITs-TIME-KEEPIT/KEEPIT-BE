package com.keepit.rental.service;

import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 응답 기한(신청 + 48시간)이 지나도록 주인이 응답하지 않은 신청을 만료 처리한다 (RENT-440).
 *
 * <p>상태를 바꾸지 않으면 기한이 지난 신청이 목록에 계속 "신청 중"으로 남고 만료 이력도 생기지 않는다.
 * 수락 자체는 {@link Rental#accept(LocalDateTime)}가 기한을 확인해 이미 막고 있어서,
 * 이 배치는 "화면과 이력을 실제 상태에 맞추는" 역할만 한다.
 *
 * <p>실행 간격 사이에 쌓인 양이 많아도 한 번에 {@link #MAX_PER_RUN}건까지만 처리하고,
 * 남은 건은 다음 실행에서 이어서 만료한다.
 */
@Service
@RequiredArgsConstructor
public class RentalExpiryService {

	/** 한 번 실행에서 만료할 최대 건수. 한 트랜잭션이 너무 많은 행을 들고 있지 않게 한다. */
	static final int MAX_PER_RUN = 500;

	private final RentalRepository rentalRepository;
	private final RentalStatusLogRepository statusLogRepository;
	private final Clock clock;

	/**
	 * 기한이 지난 신청을 만료로 바꾸고 이력을 남긴다.
	 *
	 * @return 만료 처리한 건수
	 */
	@Transactional
	public int expireOverdueRequests() {
		LocalDateTime now = LocalDateTime.now(clock);

		// 기한이 오래 지난 것부터 가져온다. 묶음을 넘는 건은 다음 실행 몫이다.
		List<Rental> overdue = rentalRepository.findAllByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
				RentalStatus.REQUESTED, now, PageRequest.of(0, MAX_PER_RUN));
		if (overdue.isEmpty()) {
			return 0;
		}

		// 상태 변경은 엔티티에 맡기고(원칙 1), 돌려받은 이력을 모은다.
		List<RentalStatusLog> logs = new ArrayList<>(overdue.size());
		for (Rental rental : overdue) {
			logs.add(rental.expire());
		}

		// 상태는 변경 감지로 반영되므로 이력만 저장하면 된다.
		statusLogRepository.saveAll(logs);
		return logs.size();
	}

}
