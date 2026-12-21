package com.keepit.clothing.repository;

import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ClothingUnavailablePeriodRepository extends JpaRepository<ClothingUnavailablePeriod, Long> {

	/** 신청 이력이 없는 옷을 물리 삭제하기 전에 대여 불가 기간 행을 한 번에 지운다. */
	@Modifying
	@Query("delete from ClothingUnavailablePeriod p where p.clothing.id in :clothingIds")
	void deleteByClothingIds(@Param("clothingIds") Collection<Long> clothingIds);

	/**
	 * 등록자가 막아 둔 원본 구간을 시작일 순으로 준다. 계산된 대여 가능 날짜는 대여(3번) availability API가 맡는다.
	 */
	@Query("""
			select p from ClothingUnavailablePeriod p
			where p.clothing.id = :clothingId
			order by p.startDate, p.id
			""")
	List<ClothingUnavailablePeriod> findAllOfClothing(@Param("clothingId") Long clothingId);

}
