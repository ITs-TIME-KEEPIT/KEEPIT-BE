package com.keepit.clothing.repository;

import com.keepit.clothing.dto.ClothingSearchCondition;
import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingCategory;
import com.keepit.clothing.entity.ClothingColor;
import com.keepit.clothing.entity.ClothingStatus;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.rental.entity.Rental;
import com.keepit.rental.entity.RentalStatus;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/**
 * 홈 옷 목록·결과 개수의 조회 조건(Specification). 목록과 개수가 matching 하나를 함께 써서 조건이 어긋나지 않게 한다.
 * 커서(idLessThan)와 지역 함께 가져오기(fetchRegion)는 목록에만 붙인다(개수 쿼리에 fetch join을 쓰면 실패한다).
 * TODO: 데이터가 늘면 (status, category, id) 커서 조회용 인덱스 검토 (마이그레이션 필요). 제목 검색은 앞에 %가 붙어 인덱스를 못 쓴다
 * TODO: 대여 불가 기간에 종료일 없는(무기한) 기간을 허용하게 되면(마이그레이션 필요) 날짜 조건에 end_date is null도 넣는다
 */
public final class ClothingSearchSpecs {

	/** LIKE 이스케이프 문자. MySQL 기본값 \는 문자열 리터럴 이스케이프와 겹쳐 쓰지 않는다. */
	private static final char LIKE_ESCAPE = '!';

	private ClothingSearchSpecs() {
	}

	/**
	 * 대여 가능(AVAILABLE)·미삭제 옷 중 조건에 맞는 옷. 값이 없는 조건은 걸지 않는다.
	 * inProgress는 날짜 필터에서 날짜를 막는 진행 중 거래 상태(호출하는 서비스가 clothing 규칙으로 넘긴다).
	 */
	public static Specification<Clothing> matching(ClothingSearchCondition condition,
			Collection<RentalStatus> inProgress) {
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

			// 날짜: 고른 기간과 하루라도 겹치는(양 끝 포함) 대여 불가 기간이나 진행 중 거래가 있는 옷은 뺀다.
			// 택배 버퍼·예약 간격은 보지 않는다. 정확한 판단은 신청 단계의 대여 파트 검증이 한다(#57 결정)
			if (condition.hasDateRange()) {
				LocalDate start = condition.startDate();
				LocalDate end = condition.endDate();

				Subquery<Integer> blocked = query.subquery(Integer.class);
				var period = blocked.from(ClothingUnavailablePeriod.class);
				blocked.select(cb.literal(1))
						.where(cb.equal(period.get("clothing"), root),
								cb.lessThanOrEqualTo(period.get("startDate"), end),
								cb.greaterThanOrEqualTo(period.get("endDate"), start));
				predicates.add(cb.not(cb.exists(blocked)));

				// 대여 파트 코드는 고치지 않고 Rental 엔티티를 읽기만 한다
				Subquery<Integer> reserved = query.subquery(Integer.class);
				var rental = reserved.from(Rental.class);
				reserved.select(cb.literal(1))
						.where(cb.equal(rental.get("clothing"), root),
								rental.get("status").in(inProgress),
								cb.lessThanOrEqualTo(rental.get("startDate"), end),
								cb.greaterThanOrEqualTo(rental.get("endDate"), start));
				predicates.add(cb.not(cb.exists(reserved)));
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
