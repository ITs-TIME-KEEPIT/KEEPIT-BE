package com.keepit.report.service;

import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import com.keepit.rental.exception.RentalErrorCode;
import com.keepit.rental.exception.RentalException;
import com.keepit.rental.repository.RentalRepository;
import com.keepit.rental.repository.RentalSupportRepository;
import com.keepit.report.dto.ReportIdResponse;
import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportType;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.report.repository.ReportRepository;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 거래 중 생긴 문제 신고 접수 (TRD-580).
 *
 * <p>1.0에서는 접수까지만 한다. 운영자가 체크포인트 사진을 보고 판단하는 화면(ADM-620)과
 * 파손 청구(DMG-930)는 범위 밖이고, 신고해도 거래 상태는 바뀌지 않는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReportService {

	/**
	 * 신고할 수 있는 거래 상태.
	 * "옷을 받지 못했어요(노쇼)" 유형이 있어 전달 전(ACCEPTED)부터 열어 두고,
	 * 거래가 끝난 뒤(COMPLETED)에도 뒤늦게 발견한 문제를 받는다.
	 * 성사되지 않은 거래(REQUESTED·REJECTED·CANCELED·EXPIRED·INVALIDATED)는 신고할 게 없다.
	 */
	private static final Set<RentalStatus> REPORTABLE_STATUSES = Collections.unmodifiableSet(
			EnumSet.of(RentalStatus.ACCEPTED, RentalStatus.HANDED_OVER, RentalStatus.RECEIVED,
					RentalStatus.RETURNED, RentalStatus.COMPLETED));

	private final ReportRepository reportRepository;
	private final RentalRepository rentalRepository;
	private final RentalSupportRepository supportRepository;

	/**
	 * 문제 신고를 접수한다. 거래 당사자(옷 주인·대여자)만 할 수 있고, 같은 거래에 여러 번 넣을 수 있다.
	 * 운영자가 모아서 판단하므로 접수 자체는 막지 않는다.
	 *
	 * <p>잠금은 거래를 바꾸는 다른 API와 같은 순서(옷 → 회원)로 건다. 옷 행은 거래 상태가
	 * 검사 뒤에 바뀌지 않게 하고, 참여자 행은 탈퇴와 순서를 맞춘다. 처리 중인 신고가 있으면
	 * 양쪽 회원 모두 탈퇴할 수 없으므로(UserRentalCleanupService), 참여자 행을 잠그지 않으면
	 * 탈퇴가 "열린 신고 없음"으로 판정한 직후 이 신고가 커밋되어 탈퇴 차단이 그냥 지나칠 수 있다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public ReportIdResponse report(Long userId, Long rentalId, ReportType type, String content) {
		// 취소·전달과 같은 순서로 옷 행을 먼저 잠그고 거래를 읽는다. 잠그지 않으면 상태를 확인한 뒤
		// 저장하기 전에 취소가 끼어들어 이미 취소된 거래에 신고가 쌓일 수 있다.
		Long clothingId = rentalRepository.findClothingIdById(rentalId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.RENTAL_NOT_FOUND));
		supportRepository.findClothingForUpdate(clothingId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.CLOTHING_NOT_FOUND));
		Rental rental = rentalRepository.findById(rentalId)
				.orElseThrow(() -> new RentalException(RentalErrorCode.RENTAL_NOT_FOUND));

		// 이 거래의 당사자만 신고할 수 있고, 신고자는 주인·대여자 중 요청한 쪽이다.
		User reporter = reporterOf(rental, userId);

		// 옷을 주고받기로 한 뒤부터 신고를 받는다. 그 전 상태는 신고할 거래가 없는 것으로 본다.
		if (!REPORTABLE_STATUSES.contains(rental.getStatus())) {
			throw new ReportException(ReportErrorCode.REPORT_STATUS_NOT_REPORTABLE);
		}

		// 공백만 들어온 상세 내용은 입력하지 않은 것으로 보고, 기타 유형은 운영자가 판단할 수 있게 내용을 받는다.
		String detail = StringUtils.hasText(content) ? content.strip() : null;
		if (type == ReportType.ETC && detail == null) {
			throw new ReportException(ReportErrorCode.REPORT_CONTENT_REQUIRED);
		}

		// 신고를 저장하는 동안 어느 쪽도 탈퇴하지 못하게 두 참여자 행을 잠그고 최신 상태를 확인한다.
		lockAndCheckParticipants(List.of(rental.getOwner().getId(), rental.getBorrower().getId()));

		// 거래 상태는 그대로 두고 신고만 쌓는다. 처리 상태는 엔티티에서 접수(RECEIVED)로 시작한다.
		Report report = reportRepository.save(Report.builder()
				.rental(rental)
				.reporter(reporter)
				.type(type)
				.content(detail)
				.build());
		return new ReportIdResponse(report.getId());
	}

	/** 신청·수락과 같은 잠금을 써서 탈퇴와 순서를 맞춘다. 탈퇴한 참여자가 있으면 접수하지 않는다. */
	private void lockAndCheckParticipants(List<Long> userIds) {
		Map<Long, UserStatus> statuses = supportRepository.lockUserStatuses(userIds);
		if (!statuses.keySet().containsAll(userIds)) {
			throw new RentalException(RentalErrorCode.USER_NOT_FOUND);
		}
		// 탈퇴한 쪽이 누구인지는 밝히지 않는다.
		if (statuses.containsValue(UserStatus.DELETED)) {
			throw new RentalException(RentalErrorCode.RENTAL_PARTICIPANT_DELETED);
		}
	}

	/** 이 거래에서 신고자로 기록할 회원. 당사자가 아니면 권한 오류를 낸다. */
	private User reporterOf(Rental rental, Long userId) {
		if (rental.isOwnedBy(userId)) {
			return rental.getOwner();
		}
		if (rental.isBorrowedBy(userId)) {
			return rental.getBorrower();
		}
		throw new RentalException(RentalErrorCode.RENTAL_ACCESS_DENIED);
	}

}
