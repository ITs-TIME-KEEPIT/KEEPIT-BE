package com.keepit.image.repository;

import com.keepit.auth.exception.AuthErrorCode;
import com.keepit.global.exception.BaseException;
import com.keepit.global.response.code.ErrorResponseCode;
import com.keepit.image.entity.Image;
import com.keepit.user.entity.UserStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ImageRepository extends JpaRepository<Image, Long> {

	/** 회원 엔티티에 남은 이전 상태 대신 잠금 대기가 끝난 시점의 업로더 상태를 읽는다. */
	@Query(value = "SELECT status FROM users WHERE id = :uploaderId FOR UPDATE", nativeQuery = true)
	Optional<String> lockUploaderStatus(@Param("uploaderId") Long uploaderId);

	/** 이미지 업로드와 옷 등록 모두 회원을 먼저 잠가 탈퇴와 이미지 쓰기가 엇갈리지 않게 한다. */
	default void lockActiveUploader(Long uploaderId) {
		// 인증 후 상태가 바뀔 수 있으므로 회원 행을 잠근 뒤 현재 상태를 읽는다.
		String status = lockUploaderStatus(uploaderId)
				.orElseThrow(() -> new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST));
		// 정지된 회원에게는 인증 오류 대신 계정 정지 상태를 안내한다.
		if (UserStatus.SUSPENDED.name().equals(status)) {
			throw new BaseException(AuthErrorCode.SUSPENDED);
		}
		// 탈퇴한 회원이 새 이미지나 옷을 등록하지 못하도록 활성 상태만 허용한다.
		if (!UserStatus.ACTIVE.name().equals(status)) {
			throw new BaseException(ErrorResponseCode.UNAUTHORIZED_REQUEST);
		}
	}

	/**
	 * 탈퇴 회원이 올린 이미지 중 등록 사진·거래 사진·영수증 어디에도 남지 않은 것만 고른다.
	 * 교체된 사진은 연결 시각이 남아 있으므로 실제 키를 대조하고, 미연결 이미지 배치와 같은 순서로 잠근다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			select i from Image i
			where i.uploader.id = :uploaderId
			  and not exists (select p.id from ClothingPhoto p where p.imageKey = i.imageKey)
			  and not exists (select r.id from RentalPhoto r where r.imageKey = i.imageKey)
			  and not exists (select d.id from DamageClaim d where d.receiptImageKey = i.imageKey)
			order by i.id
			""")
	List<Image> findUnreferencedByUploaderIdForUpdate(@Param("uploaderId") Long uploaderId);

	/**
	 * 삭제한 옷 한 벌의 사진 키 중, 등록 사진·거래 사진·영수증 어디에도 남지 않은 업로더 본인의 이미지만 고른다(#104).
	 * 키로만 고르므로 회원의 다른 업로드는 대상이 아니다. 다른 정리 작업과 같은 id 순서로 잠근다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			select i from Image i
			where i.uploader.id = :uploaderId
			  and i.imageKey in :keys
			  and not exists (select p.id from ClothingPhoto p where p.imageKey = i.imageKey)
			  and not exists (select r.id from RentalPhoto r where r.imageKey = i.imageKey)
			  and not exists (select d.id from DamageClaim d where d.receiptImageKey = i.imageKey)
			order by i.id
			""")
	List<Image> findUnreferencedByKeysForUpdate(@Param("uploaderId") Long uploaderId,
			@Param("keys") Collection<String> keys);

	/**
	 * 업로더 본인의 미연결 이미지만 연결 상태로 바꾸고, 바뀐 행 수를 돌려준다.
	 * 호출하는 쪽은 돌려받은 수가 요청 id 수와 같은지 확인한다(다르면 없는 이미지·남의 이미지·이미 연결된 이미지가 섞인 것).
	 * 조건을 WHERE에 두어 같은 이미지를 두 번 연결하지 못하게 하고(InnoDB 행 잠금), 호출하는 트랜잭션 안에서 실행해야 한다.
	 * bulk update는 Auditing을 거치지 않으므로 updated_at도 직접 넣는다.
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
			update Image i
			set i.linkedAt = :now, i.updatedAt = :now
			where i.id in :ids
			  and i.linkedAt is null
			  and i.uploader.id = :uploaderId
			""")
	int link(@Param("ids") Collection<Long> ids, @Param("uploaderId") Long uploaderId,
			@Param("now") LocalDateTime now);

	/**
	 * 정리 대상(서버 수신 시각이 cutoff보다 이른 미연결 이미지)을 id 순으로 잠가서 조회한다(#72).
	 * 행 잠금으로 같은 이미지에 대한 연결(link)과 순서를 정한다. 호출하는 트랜잭션 안에서 실행해야 한다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			select i from Image i
			where i.linkedAt is null
			  and i.serverReceivedAt < :cutoff
			order by i.id
			""")
	List<Image> findUnlinkedReceivedBefore(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);

	/**
	 * 주어진 id 중 아직 미연결인 이미지 행만 지우고, 지운 행 수를 돌려준다(#72).
	 * 잠근 뒤에 부르지만, 연결된 행을 지우지 않도록 조건을 한 번 더 건다.
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
			delete from Image i
			where i.id in :ids
			  and i.linkedAt is null
			""")
	int deleteUnlinkedByIds(@Param("ids") Collection<Long> ids);

}
