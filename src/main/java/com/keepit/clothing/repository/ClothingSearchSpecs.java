package com.keepit.clothing.repository;

import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingStatus;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/**
 * 홈 옷 목록·결과 개수의 조회 조건(Specification). 목록과 개수가 matching 하나를 함께 써서 조건이 어긋나지 않게 한다.
 * 커서(idLessThan)와 지역 함께 가져오기(fetchRegion)는 목록에만 붙인다(개수 쿼리에 fetch join을 쓰면 실패한다).
 * TODO: 데이터가 늘면 (status, category, id) 커서 조회용 인덱스 검토 (마이그레이션 필요). 제목 검색은 앞에 %가 붙어 인덱스를 못 쓴다
 */
public final class ClothingSearchSpecs {

	/** LIKE 이스케이프 문자. MySQL 기본값 \는 문자열 리터럴 이스케이프와 겹쳐 쓰지 않는다. */
	private static final char LIKE_ESCAPE = '!';

	private ClothingSearchSpecs() {
	}

	/**
	 * 대여 가능(AVAILABLE)·미삭제 옷 중 조건에 맞는 옷. 값이 없는 조건은 걸지 않는다.
	 */
	public static Specification<Clothing> matching(ClothingSearchCondition condition) {
		return (root, query, cb) -> {
			// 기본 조건: 대여 가능하고 삭제되지 않은 옷만
			List<Predicate> predicates = new ArrayList<>();
			predicates.add(cb.equal(root.get("status"), ClothingStatus.AVAILABLE));
			predicates.add(cb.isNull(root.get("deletedAt")));

			// 카테고리·지역: 하나만 고른다. 없는 지역 id면 결과가 비어 있을 뿐 오류는 아니다
			if (condition.category() != null) {
				predicates.add(cb.equal(root.get("category"), condition.category()));
			}
			if (condition.regionId() != null) {
				predicates.add(cb.equal(root.get("region").get("id"), condition.regionId()));
			}

			// 사이즈: 고른 것 중 하나와 정확히 일치. 잡화는 FREE로 저장되므로 사이즈를 고르면 잡화를 뺀다
			if (condition.sizes() != null) {
				predicates.add(root.get("size").in(condition.sizes()));
				predicates.add(cb.notEqual(root.get("category"), ClothingCategory.ACC));
			}

			// 대여료: 양쪽 포함, 한쪽만 와도 된다
			if (condition.minFee() != null) {
				predicates.add(cb.greaterThanOrEqualTo(root.get("rentalFee"), condition.minFee()));
			}
			if (condition.maxFee() != null) {
				predicates.add(cb.lessThanOrEqualTo(root.get("rentalFee"), condition.maxFee()));
			}

			// 컬러: 고른 색 중 하나라도 있는 옷. join하면 색 수만큼 행이 늘어 목록·개수가 부풀므로 exists로 확인한다
			if (condition.colors() != null) {
				Subquery<Integer> colorMatch = query.subquery(Integer.class);
				var color = colorMatch.from(ClothingColor.class);
				colorMatch.select(cb.literal(1))
						.where(cb.equal(color.get("clothing"), root),
								color.get("id").get("color").in(condition.colors()));
				predicates.add(cb.exists(colorMatch));
			}

			// 검색어: 제목 포함 검색. 검색어의 %·_는 와일드카드가 아니라 글자로 찾는다
			if (condition.keyword() != null) {
				String pattern = "%" + escapeLike(condition.keyword()) + "%";
				predicates.add(cb.like(root.get("title"), pattern, LIKE_ESCAPE));
			}

			return cb.and(predicates.toArray(Predicate[]::new));
		};
	}

	/** 커서 방식 목록: cursor가 있으면 그보다 작은 id만. */
	public static Specification<Clothing> idLessThan(Long cursor) {
		return (root, query, cb) -> cursor == null
				? cb.conjunction()
				: cb.lessThan(root.get("id"), cursor);
	}

	/** 목록 카드에 쓰는 지역을 함께 가져온다(N+1 방지). 개수 쿼리에는 붙이지 않는다. */
	public static Specification<Clothing> fetchRegion() {
		return (root, query, cb) -> {
			root.fetch("region");
			return cb.conjunction();
		};
	}

	private static String escapeLike(String keyword) {
		// 이스케이프 문자 자신을 먼저 바꾼 뒤 와일드카드를 바꾼다
		return keyword.replace(String.valueOf(LIKE_ESCAPE), LIKE_ESCAPE + "" + LIKE_ESCAPE)
				.replace("%", LIKE_ESCAPE + "%")
				.replace("_", LIKE_ESCAPE + "_");
	}

}
