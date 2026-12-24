package com.keepit.user.repository;

import com.keepit.user.entity.User;
import com.keepit.user.entity.UserRole;
import com.keepit.user.entity.UserStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

	// UNIQUE 인덱스에 원자적으로 쓰기 잠금을 잡아 동시 최초 로그인도 같은 회원 행으로 직렬화한다.
	@Modifying
	@Query(value = """
			INSERT INTO users (kakao_id, role, status, created_at, updated_at)
			VALUES (:kakaoId, 'USER', 'ACTIVE', CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
			ON DUPLICATE KEY UPDATE id = id
			""", nativeQuery = true)
	void ensureUserAndLock(@Param("kakaoId") String kakaoId);

	// 여러 회원 행을 ID 순으로 잠가, 같은 회원들을 잠그는 대여 신청·수락과 잠금 순서를 맞춘다.
	@Query(value = "SELECT id FROM users WHERE id IN (:ids) ORDER BY id ASC FOR UPDATE", nativeQuery = true)
	List<Long> lockIdsInOrder(@Param("ids") Collection<Long> ids);

	// 회원 행에 쓰기 잠금을 걸어 프로필 변경과 탈퇴가 같은 회원의 상태를 순차적으로 확인하도록 한다.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.id = :id")
	Optional<User> lockById(@Param("id") Long id);

	// 거래 상대방이 받은 알림은 남기고 탈퇴 회원이 수신한 알림만 지운다.
	@Modifying
	@Query("delete from Notification n where n.user.id = :userId")
	void deleteReceivedNotifications(@Param("userId") Long userId);

	// 읽기 전용 지역 매핑까지 DB 기본값으로 되돌리고, 변경 전 개인정보가 든 엔티티는 분리한다.
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query(value = """
			UPDATE users
			SET status = 'DELETED', kakao_id = NULL, nickname = NULL, phone = NULL,
			    profile_image_key = NULL, region_id = DEFAULT, role = 'USER',
			    suspend_reason = NULL, suspended_at = NULL, suspended_until = NULL,
			    delete_reason = NULL, terms_agreed_at = NULL, privacy_agreed_at = NULL,
			    deleted_at = :now, updated_at = :now
			WHERE id = :userId AND status = 'ACTIVE'
			""", nativeQuery = true)
	int anonymizeForDeletion(@Param("userId") Long userId, @Param("now") LocalDateTime now);

	// 필터에는 회원 식별값, 권한, 상태 및 프로필 완료 여부만 전달한다.
	interface AccountSession {
		Long getMemberId();
		UserRole getRole();
		UserStatus getStatus();
		Long getSessionId();
		int getProfileComplete();
	}

	// MySQL ICU의 공백 집합을 Java String.isBlank의 Character.isWhitespace와 맞춘다.
	String NON_BLANK = "[^\\u0009-\\u000D\\u001C-\\u0020\\u1680\\u2000-\\u2006\\u2008-\\u200A\\u2028\\u2029\\u205F\\u3000]";

	default Optional<AccountSession> findAccountSession(long id) {
		return selectAccountSession(id, NON_BLANK);
	}

	@Query(value = """
			select u.id as memberId, u.role as role, u.status as status, t.id as sessionId,
			       case when regexp_like(u.nickname, :nonBlank) and regexp_like(u.phone, :nonBlank)
			            then 1 else 0 end as profileComplete
			from users u left join refresh_tokens t on t.user_id = u.id
			where u.id = :id
			""", nativeQuery = true)
	Optional<AccountSession> selectAccountSession(@Param("id") long id, @Param("nonBlank") String nonBlank);

	Optional<User> findByKakaoId(String kakaoId);

	// 정지 회원도 닉네임을 점유하며 탈퇴 회원의 닉네임은 NULL이다. 고유 인덱스와 같은 식으로 비교한다.
	@Query(value = """
			SELECT EXISTS (
			    SELECT 1 FROM users
			    WHERE (CASE WHEN OCTET_LENGTH(TRIM(nickname)) > 0 THEN TRIM(nickname) ELSE NULL END) COLLATE utf8mb4_0900_bin = :nickname
			)
			""", nativeQuery = true)
	int nicknameExists(@Param("nickname") String nickname);

}
