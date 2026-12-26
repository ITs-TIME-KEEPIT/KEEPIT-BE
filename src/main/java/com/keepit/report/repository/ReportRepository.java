package com.keepit.report.repository;

import com.keepit.report.entity.Report;
import com.keepit.report.entity.ReportStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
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

	/**
	 * 운영자가 보는 신고 목록 (ADM-620). 최신 접수순.
	 *
	 * <p>{@code status}가 null이면 전체를 준다. 목록 한 줄마다 거래와 양쪽 회원을 보여주므로
	 * 함께 가져와 건마다 추가 쿼리가 나가지 않게 한다.
	 */
	@Query("""
			select p from Report p
			join fetch p.rental r
			join fetch r.owner
			join fetch r.borrower
			join fetch p.reporter
			where (:status is null or p.status = :status)
			order by p.createdAt desc, p.id desc
			""")
	List<Report> findAllForAdmin(@Param("status") ReportStatus status);

	/**
	 * 처리 상태를 바꾸기 위해 신고 행을 잠그고 가져온다.
	 *
	 * <p>잠그지 않으면 운영자 둘이 같은 신고를 동시에 처리할 때 나중 요청이 앞 요청의
	 * 결과를 보지 못하고 종결을 덮어쓸 수 있다. 연관 엔티티는 같은 트랜잭션 안에서
	 * 한 건씩 읽으면 되므로 신고 행만 잠근다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select p from Report p where p.id = :id")
	Optional<Report> findByIdForUpdate(@Param("id") Long id);
}
