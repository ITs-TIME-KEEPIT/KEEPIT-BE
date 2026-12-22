package com.keepit.report.repository;

import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 거래 문제 신고 저장소 (TRD-580).
 */
public interface ReportRepository extends JpaRepository<Report, Long> {

	/** 신고한 쪽과 신고당한 쪽을 모두 확인하기 위해 신고가 접수된 거래의 양쪽 참여자를 조회한다. */
	@Query("""
			select count(p) > 0 from Report p
			join p.rental r
			where (r.owner.id = :userId or r.borrower.id = :userId)
			  and p.status in :statuses
			""")
	boolean existsByRentalParticipantAndStatusIn(@Param("userId") Long userId,
			@Param("statuses") Collection<ReportStatus> statuses);
}
