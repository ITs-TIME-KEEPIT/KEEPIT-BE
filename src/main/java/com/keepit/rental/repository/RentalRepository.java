package com.keepit.rental.repository;

import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RentalRepository extends JpaRepository<Rental, Long> {

	/** 탈퇴 잠금 대상에는 만료 배치가 아직 처리하지 않은 신청의 옷도 포함한다. */
	@Query("""
			select distinct r.clothing.id from Rental r
			where r.borrower.id = :borrowerId
			  and r.status = com.keepit.rental.entity.RentalStatus.REQUESTED
			""")
	List<Long> findRequestedClothingIdsByBorrowerId(@Param("borrowerId") Long borrowerId);

	/** 탈퇴가 대기 신청을 종료하며 알림을 저장할 상대 회원. 만료 전후와 무관하게 넓게 모아 함께 잠근다. */
	@Query("""
			select distinct case when r.owner.id = :userId then r.borrower.id else r.owner.id end
			from Rental r
			where (r.owner.id = :userId or r.borrower.id = :userId)
			  and r.status = com.keepit.rental.entity.RentalStatus.REQUESTED
			""")
	List<Long> findPendingCounterpartIds(@Param("userId") Long userId);

	/** 옷 주인과 대여자 중 어느 쪽으로든 참여한 거래가 지정한 상태에 있는지 확인한다. */
	@Query("""
			select count(r) > 0 from Rental r
			where (r.owner.id = :userId or r.borrower.id = :userId)
			  and r.status in :statuses
			""")
	boolean existsByParticipantAndStatusIn(@Param("userId") Long userId,
			@Param("statuses") Collection<RentalStatus> statuses);

	/** 응답 기한을 넘긴 신청은 만료 배치가 처리하므로 기한 정각까지의 신청만 조회한다. */
	@Query("""
			select r from Rental r
			where (r.owner.id = :userId or r.borrower.id = :userId)
			  and r.status = com.keepit.rental.entity.RentalStatus.REQUESTED
			  and r.expiresAt >= :now
			order by r.id
			""")
	List<Rental> findPendingRequestsByParticipant(@Param("userId") Long userId,
			@Param("now") LocalDateTime now);

	/** 같은 옷의 특정 상태 대여 건. 일정 검증(예약 상태)과 수락 시 무효 처리(신청 상태)에 쓴다. */
	List<Rental> findAllByClothingIdAndStatusIn(Long clothingId, Collection<RentalStatus> statuses);

	/** 신청 엔티티를 읽지 않고 옷 id만 꺼낸다. 옷 행을 잠그기 전에 쓴다. */
	@Query("select r.clothing.id from Rental r where r.id = :rentalId")
	Optional<Long> findClothingIdById(@Param("rentalId") Long rentalId);

	/**
	 * 내 옷에 들어온 신청 (RENT-420). 옷·상태는 넘기지 않으면(null) 거르지 않는다.
	 * 옷과 신청자를 한 번에 가져와서(fetch join) 목록을 만들 때 건마다 추가 쿼리가 나가지 않게 한다.
	 */
	@Query("""
			select r from Rental r
			join fetch r.clothing c
			join fetch r.borrower b
			where r.owner.id = :ownerId
			  and (:clothingId is null or c.id = :clothingId)
			  and (:status is null or r.status = :status)
			order by r.requestedAt desc
			""")
	List<Rental> findReceivedRequests(@Param("ownerId") Long ownerId,
			@Param("clothingId") Long clothingId,
			@Param("status") RentalStatus status);

	/**
	 * 내가 빌린 거래 한 묶음 (MYP-601 "빌린 옷" 탭). 거래 id 내림차순으로 Pageable 크기만큼 준다.
	 * 카드에 쓰는 옷·지역·상대(옷 주인)를 한 번에 가져와 건마다 추가 쿼리가 나가지 않게 한다.
	 *
	 * <p>id 내림차순은 최신 신청순과 같은 순서다. 신청 시각은 신청을 만들 때 박히고 id는 그 뒤에
	 * 자동으로 올라가서 두 순서가 어긋나지 않는다. 커서를 거래 id 하나로 둘 수 있는 것도 그래서다.
	 */
	@Query("""
			select r from Rental r
			join fetch r.clothing c
			join fetch c.region
			join fetch r.owner
			where r.borrower.id = :borrowerId
			order by r.id desc
			""")
	Slice<Rental> findBorrowedFirstPage(@Param("borrowerId") Long borrowerId, Pageable pageable);

	/** 빌린 옷 탭의 다음 묶음. 앞 묶음의 마지막 거래보다 id가 작은 것만 읽어 같은 건을 두 번 주지 않는다. */
	@Query("""
			select r from Rental r
			join fetch r.clothing c
			join fetch c.region
			join fetch r.owner
			where r.borrower.id = :borrowerId
			  and r.id < :cursor
			order by r.id desc
			""")
	Slice<Rental> findBorrowedAfterCursor(@Param("borrowerId") Long borrowerId, @Param("cursor") Long cursor,
			Pageable pageable);

	/** 내가 빌려준 거래 한 묶음 (MYP-601 "빌려준 옷" 탭). 상대는 대여자이고, 나머지는 빌린 옷 탭과 같다. */
	@Query("""
			select r from Rental r
			join fetch r.clothing c
			join fetch c.region
			join fetch r.borrower
			where r.owner.id = :ownerId
			order by r.id desc
			""")
	Slice<Rental> findLentFirstPage(@Param("ownerId") Long ownerId, Pageable pageable);

	/** 빌려준 옷 탭의 다음 묶음. */
	@Query("""
			select r from Rental r
			join fetch r.clothing c
			join fetch c.region
			join fetch r.borrower
			where r.owner.id = :ownerId
			  and r.id < :cursor
			order by r.id desc
			""")
	Slice<Rental> findLentAfterCursor(@Param("ownerId") Long ownerId, @Param("cursor") Long cursor,
			Pageable pageable);

	/**
	 * 응답 기한이 지난 신청의 id (RENT-440 자동 만료 배치). 기한이 오래 지난 것부터 묶음 단위로 가져온다.
	 * {@code idx_rentals_status_expires (status, expires_at)}를 그대로 탄다.
	 *
	 * <p>엔티티가 아니라 id만 읽는 이유는, 실제 만료는 옷 행을 잠근 뒤 건마다 상태를 다시 확인하고
	 * 처리하기 때문이다. 여기서 읽은 상태는 잠그기 전 값이라 그대로 믿을 수 없다.
	 */
	@Query("""
			select r.id from Rental r
			where r.status = :status
			  and r.expiresAt < :now
			order by r.expiresAt asc
			""")
	List<Long> findOverdueRequestIds(@Param("status") RentalStatus status, @Param("now") LocalDateTime now,
			Pageable pageable);

}
