package com.keepit.rental.repository;

import com.keepit.clothing.entity.Clothing;
import com.keepit.clothing.entity.ClothingUnavailablePeriod;
import com.keepit.rental.entity.RentalPeriod;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** 대여 신청과 거래 상태 변경에 필요한 옷·회원 조회 및 잠금을 담당한다. */
@Repository
@RequiredArgsConstructor
public class RentalSupportRepository {

	private final EntityManager em;

	/** 회원 ID 오름차순으로 행을 잠그고 영속성 컨텍스트와 무관하게 현재 상태를 읽는다. */
	public Map<Long, UserStatus> lockUserStatuses(List<Long> userIds) {
		// 주인과 대여자가 뒤바뀐 두 거래도 같은 순서로 잠그고, 기존 회원 엔티티는 재사용하지 않는다.
		List<?> rows = em.createNativeQuery("""
				SELECT id, status FROM users
				WHERE id IN (:userIds)
				ORDER BY id FOR UPDATE
				""")
				.setParameter("userIds", userIds)
				.getResultList();

		// 잠금 순서와 관계없이 참여자별 상태와 누락 여부를 확인할 수 있게 한다.
		Map<Long, UserStatus> statuses = new LinkedHashMap<>();
		for (Object row : rows) {
			Object[] values = (Object[]) row;
			statuses.put(((Number) values[0]).longValue(), UserStatus.valueOf((String) values[1]));
		}
		return statuses;
	}

	public Optional<User> findUser(Long userId) {
		return Optional.ofNullable(em.find(User.class, userId));
	}

	public Optional<Clothing> findClothing(Long clothingId) {
		return Optional.ofNullable(em.find(Clothing.class, clothingId));
	}

	/**
	 * 옷 행을 SELECT ... FOR UPDATE로 잠근다. 트랜잭션이 끝날 때까지 같은 옷을 잠그려는 다른 요청은 기다린다.
	 * 같은 옷의 두 신청이 동시에 수락돼 날짜가 겹치는 것을 막는 데 쓴다.
	 */
	public Optional<Clothing> findClothingForUpdate(Long clothingId) {
		return Optional.ofNullable(em.find(Clothing.class, clothingId, LockModeType.PESSIMISTIC_WRITE));
	}

	/** 옷 주인이 대여 불가로 막아 둔 기간. */
	public List<RentalPeriod> findUnavailablePeriods(Long clothingId) {
		return em.createQuery(
						"select p from ClothingUnavailablePeriod p where p.clothing.id = :clothingId",
						ClothingUnavailablePeriod.class)
				.setParameter("clothingId", clothingId)
				.getResultStream()
				.map(p -> new RentalPeriod(p.getStartDate(), p.getEndDate()))
				.toList();
	}

}
