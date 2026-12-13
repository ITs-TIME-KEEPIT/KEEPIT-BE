package com.keepit.user.repository;

import com.keepit.rental.entity.RentalStatus;
import com.keepit.user.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ProfileQueryRepository {

	private final EntityManager em;

	public Optional<User> findUserWithRegion(Long userId) {
		// 응답에 필요한 지역을 회원과 함께 읽어 추가 조회를 막는다.
		return Optional.ofNullable(em.createQuery("""
				select u from User u join fetch u.region where u.id = :userId
				""", User.class)
				.setParameter("userId", userId)
				.getSingleResultOrNull());
	}

	public long countClothes(Long userId) {
		// 삭제한 옷만 제외해 대여 중지한 옷도 집계에 포함한다.
		return em.createQuery("""
				select count(c) from Clothing c where c.owner.id = :userId and c.deletedAt is null
				""", Long.class)
				.setParameter("userId", userId)
				.getSingleResult();
	}

	public RentalActivitySummary countRentalActivity(Long userId, Set<RentalStatus> inProgress, RentalStatus completed) {
		// 빌린 거래와 빌려준 거래를 함께 조회해 두 상태 그룹의 개수를 한 번에 센다.
		Tuple counts = em.createQuery("""
				select count(case when r.status in :inProgress then 1 end),
				       count(case when r.status = :completed then 1 end)
				from Rental r
				where r.owner.id = :userId or r.borrower.id = :userId
				""", Tuple.class)
				.setParameter("userId", userId)
				.setParameter("inProgress", inProgress)
				.setParameter("completed", completed)
				.getSingleResult();
		return new RentalActivitySummary(counts.get(0, Long.class), counts.get(1, Long.class));
	}

}
