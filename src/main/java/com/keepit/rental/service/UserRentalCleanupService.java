package com.keepit.rental.service;

import com.keepit.global.exception.BaseException;
import com.keepit.notification.entity.NotificationType;
import com.keepit.notification.service.NotificationService;
import com.keepit.rental.entity.ActorType;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.entity.RentalStatusLog;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalStatusLogRepository;
import com.keepit.report.entity.ReportStatus;
import com.keepit.report.repository.ReportRepository;
import com.keepit.user.entity.User;
import com.keepit.user.exception.UserErrorCode;
import java.time.LocalDateTime;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 회원 탈퇴 트랜잭션에서 거래 확인과 대기 신청 종료를 따로 호출한다. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class UserRentalCleanupService {

	// 처리가 끝난 신고는 탈퇴를 막지 않는다.
	private static final Set<ReportStatus> OPEN_REPORT_STATUSES = Set.of(ReportStatus.RECEIVED, ReportStatus.REVIEWING);

	private final RentalRepository rentalRepository;
	private final RentalStatusLogRepository statusLogRepository;
	private final ReportRepository reportRepository;
	private final NotificationService notificationService;

	public void validateUserDeletion(Long userId) {
		// 거래와 신고가 모두 남아 있으면 진행 중인 거래를 먼저 안내한다.
		if (rentalRepository.existsByParticipantAndStatusIn(userId, RentalStatus.IN_PROGRESS)) {
			throw new BaseException(UserErrorCode.USER_DELETE_BLOCKED_BY_RENTAL);
		}

		// 거래가 끝났어도 신고 처리 중에는 양쪽 회원 모두 탈퇴할 수 없다.
		if (reportRepository.existsByRentalParticipantAndStatusIn(userId, OPEN_REPORT_STATUSES)) {
			throw new BaseException(UserErrorCode.USER_DELETE_BLOCKED_BY_REPORT);
		}
	}

	public void closePendingRequests(Long userId, LocalDateTime now) {
		// 탈퇴 기준 시각에 응답 기한이 남아 있는 신청만 종료한다.
		for (Rental rental : rentalRepository.findPendingRequestsByParticipant(userId, now)) {
			// 본인이 낸 신청은 직접 취소하고 본인 옷에 들어온 신청은 시스템이 무효화한다.
			boolean borrowerLeaves = rental.isBorrowedBy(userId);
			RentalStatusLog log = borrowerLeaves
					? rental.cancel(ActorType.BORROWER, null)
					: rental.invalidateByUserDelete();

			// 신청 상태와 이력을 탈퇴 트랜잭션에서 함께 저장한다.
			statusLogRepository.save(log);

			// 남은 거래 상대방에게 일반 취소 또는 무효 알림을 보낸다. 탈퇴가 롤백되면 알림도 취소된다.
			User recipient = borrowerLeaves ? rental.getOwner() : rental.getBorrower();
			NotificationType type = borrowerLeaves ? NotificationType.CANCELED : NotificationType.INVALIDATED;
			notificationService.notifyRental(recipient, rental, type);
		}
	}
}
