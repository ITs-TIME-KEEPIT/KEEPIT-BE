package com.keepit.clothing.repository;

import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingColorId;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ClothingColorRepository extends JpaRepository<ClothingColor, ClothingColorId> {

	/** 신청 이력이 없는 옷을 물리 삭제하기 전에 색상 행을 한 번에 지운다. */
	@Modifying
	@Query("delete from ClothingColor c where c.id.clothingId in :clothingIds")
	void deleteByClothingIds(@Param("clothingIds") Collection<Long> clothingIds);

	/** 이 옷의 컬러 전부. 순서는 보장하지 않는다(DB 정렬은 이름순이라, 화면 순서는 조회하는 쪽에서 Color 선언 순서로 정렬). */
	@Query("""
			select c from ClothingColor c
			where c.clothing.id = :clothingId
			""")
	List<ClothingColor> findAllOfClothing(@Param("clothingId") Long clothingId);

}
