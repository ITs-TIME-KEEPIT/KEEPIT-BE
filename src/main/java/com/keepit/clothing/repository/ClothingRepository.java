package com.keepit.clothing.repository;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.rental.entity.RentalStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 옷 조회·잠금. 홈 목록·결과 개수는 JpaSpecificationExecutor와 ClothingSearchSpecs 조건으로 조회한다.
 */
public interface ClothingRepository extends JpaRepository<Clothing, Long>, JpaSpecificationExecutor<Clothing> {

	/**
	 * 프로필 올린 옷 목록(BRW-220)의 "대여 가능" 탭 조건. 반대(not)가 "대여 중지·거래 중" 탭이다.
	 * 대여 가능 = 상태가 :availableStatus(AVAILABLE)이고 :inProgress 상태(진행 중) 거래가 없는 옷.
	 * 기획 확인 대기 중인 피그마 기준이라, 바뀌면 이 조건만 고친다(목록·개수 쿼리가 함께 쓴다). 별칭 c는 Clothing.
	 */
	String AVAILABLE_TAB_CONDITION = """
			(c.status = :availableStatus
			 and not exists (select r.id from Rental r where r.clothing = c and r.status in :inProgress))""";

	/**
	 * 상세. 대여 중지(PAUSED) 옷도 주고, 삭제된 옷은 주지 않는다. 지역·등록자를 함께 가져온다.
	 */
	@Query("""
			select c from Clothing c
			join fetch c.region
			join fetch c.owner
			where c.id = :id
			  and c.deletedAt is null
			""")
	Optional<Clothing> findDetail(@Param("id") Long id);

	/**
	 * 옷 행 하나를 SELECT ... FOR UPDATE로 잠근다. 대여 파트(RentalSupportRepository.findClothingForUpdate)와
	 * 같은 PK 기준 잠금이라, 대여 신청·수락과 옷 상태 변경이 같은 옷에서 동시에 일어나면 한쪽이 기다린다.
	 * 지역·등록자 행까지 잠그지 않도록 join fetch는 쓰지 않고, 삭제 여부는 잠근 뒤 호출하는 쪽에서 확인한다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Clothing c where c.id = :id")
	Optional<Clothing> findByIdForUpdate(@Param("id") Long id);

	/** 탈퇴 시 잠금 전후에 비교할 수 있도록 이미 삭제한 옷까지 ID 오름차순으로 읽는다. */
	@Query("select c.id from Clothing c where c.owner.id = :ownerId order by c.id asc")
	List<Long> findAllIdsByOwnerId(@Param("ownerId") Long ownerId);

	/** 옷 주인과 대여자가 서로의 옷을 빌린 경우에도 같은 순서로 옷 행만 잠근다. */
	@Query(value = "SELECT id FROM clothes WHERE id IN (:ids) ORDER BY id ASC FOR UPDATE", nativeQuery = true)
	List<Long> lockIdsInOrder(@Param("ids") Collection<Long> ids);

	/** 신청 상태와 무관하게 거래에서 한 번이라도 참조한 옷은 물리 삭제 대상에서 제외한다. */
	@Query("select distinct r.clothing.id from Rental r where r.clothing.id in :clothingIds")
	Set<Long> findIdsWithRentalHistory(@Param("clothingIds") Collection<Long> clothingIds);

	/** 이미 숨긴 옷의 삭제 시각은 보존하고, 벌크 변경으로 생략되는 수정 시각도 함께 기록한다. */
	@Modifying
	@Query("""
			update Clothing c set c.deletedAt = :now, c.updatedAt = :now
			where c.id in :clothingIds and c.deletedAt is null
			""")
	void softDeleteByIds(@Param("clothingIds") Collection<Long> clothingIds, @Param("now") LocalDateTime now);

	/**
	 * 이 옷에 주어진 상태의 대여 건이 하나라도 있는지(옷 삭제 전 진행 중 거래 확인).
	 * 대여 파트 코드는 고치지 않고 Rental 엔티티를 직접 읽는다. 어떤 상태를 볼지는 호출하는 쪽(clothing)이 정한다.
	 */
	@Query("""
			select count(r) > 0 from Rental r
			where r.clothing.id = :clothingId
			  and r.status in :statuses
			""")
	boolean existsRentalInStatuses(@Param("clothingId") Long clothingId,
			@Param("statuses") Collection<RentalStatus> statuses);

	/**
	 * 내 옷 목록(커서 방식, MYP-610). 등록자 본인의 미삭제 옷을 최신 등록순(id 내림차순)으로 준다.
	 * status가 null이면 AVAILABLE·PAUSED 모두, cursor가 null이면 처음부터. 카드에 지역이 없어 join fetch는 하지 않는다.
	 */
	@Query("""
			select c from Clothing c
			where c.owner.id = :ownerId
			  and c.deletedAt is null
			  and (:status is null or c.status = :status)
			  and (:cursor is null or c.id < :cursor)
			order by c.id desc
			""")
	Slice<Clothing> findMyList(@Param("ownerId") Long ownerId, @Param("status") ClothingStatus status,
			@Param("cursor") Long cursor, Pageable pageable);

	/**
	 * 여러 옷의 주어진 상태 대여 기간을 한 번에 가져온다(내 옷 목록의 진행 중 거래, N+1 방지).
	 * 옷마다 시작일 순. 대여 파트 코드는 고치지 않고 Rental 엔티티를 직접 읽는다.
	 */
	@Query("""
			select new com.keepit.clothing.repository.ClothingRentalPeriodRow(r.clothing.id, r.startDate, r.endDate)
			from Rental r
			where r.clothing.id in :clothingIds
			  and r.status in :statuses
			order by r.clothing.id, r.startDate, r.id
			""")
	List<ClothingRentalPeriodRow> findRentalPeriods(@Param("clothingIds") Collection<Long> clothingIds,
			@Param("statuses") Collection<RentalStatus> statuses);

	/**
	 * 여러 옷의 대여 집계를 한 번에 구한다(내 옷 목록, N+1 방지). 대여 건이 없는 옷은 결과에 없다.
	 * <ul>
	 *   <li>수락 가능한 신청: requested 상태이면서 응답 마감(expires_at)이 now 이후(같은 시각 포함)이고
	 *       받는 날이 today 이후(오늘 포함)인 신청. Rental.accept가 막지 않는 조건과 같다.</li>
	 *   <li>그 신청 수와 가장 이른 응답 마감 시각</li>
	 *   <li>completed 상태 거래의 가장 최근 완료 시각(completed_at)</li>
	 * </ul>
	 */
	@Query("""
			select new com.keepit.clothing.repository.ClothingRentalSummaryRow(
			    r.clothing.id,
			    sum(case when r.status = :requested and r.expiresAt >= :now and r.startDate >= :today
			             then 1 else 0 end),
			    min(case when r.status = :requested and r.expiresAt >= :now and r.startDate >= :today
			             then r.expiresAt else null end),
			    max(case when r.status = :completed then r.completedAt else null end))
			from Rental r
			where r.clothing.id in :clothingIds
			  and r.status in (:requested, :completed)
			group by r.clothing.id
			""")
	List<ClothingRentalSummaryRow> summarizeRentals(@Param("clothingIds") Collection<Long> clothingIds,
			@Param("requested") RentalStatus requested, @Param("completed") RentalStatus completed,
			@Param("now") LocalDateTime now, @Param("today") LocalDate today);

	/**
	 * 프로필 올린 옷 목록(커서 방식, BRW-220). 그 회원의 미삭제 옷 중 탭에 맞는 옷을 최신 등록순(id 내림차순)으로 준다.
	 * available이 true면 대여 가능 탭, false면 대여 중지·거래 중 탭(AVAILABLE_TAB_CONDITION의 반대).
	 * 카드에 쓰는 지역을 함께 가져온다(N+1 방지). 회원 상태는 보지 않는다(홈 목록과 같음).
	 */
	@Query("""
			select c from Clothing c
			join fetch c.region
			where c.owner.id = :ownerId
			  and c.deletedAt is null
			  and (case when """ + AVAILABLE_TAB_CONDITION + """
			   then true else false end) = :available
			  and (:cursor is null or c.id < :cursor)
			order by c.id desc
			""")
	Slice<Clothing> findOwnedInTab(@Param("ownerId") Long ownerId, @Param("available") boolean available,
			@Param("availableStatus") ClothingStatus availableStatus,
			@Param("inProgress") Collection<RentalStatus> inProgress,
			@Param("cursor") Long cursor, Pageable pageable);

	/**
	 * 프로필 올린 옷 목록의 탭별 개수(목록과 같은 탭 조건). 옷이 하나도 없으면 두 값 모두 null로 온다.
	 */
	@Query("""
			select new com.keepit.clothing.repository.ClothingTabCountRow(
			    sum(case when """ + AVAILABLE_TAB_CONDITION + """
			     then 1 else 0 end),
			    sum(case when """ + AVAILABLE_TAB_CONDITION + """
			     then 0 else 1 end))
			from Clothing c
			where c.owner.id = :ownerId
			  and c.deletedAt is null
			""")
	ClothingTabCountRow countOwnedTabs(@Param("ownerId") Long ownerId,
			@Param("availableStatus") ClothingStatus availableStatus,
			@Param("inProgress") Collection<RentalStatus> inProgress);

}
