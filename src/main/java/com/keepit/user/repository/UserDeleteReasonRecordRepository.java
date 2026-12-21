package com.keepit.user.repository;

import com.keepit.user.entity.UserDeleteReasonRecord;
import org.springframework.data.jpa.repository.JpaRepository;

/** 회원 행과 별도로 탈퇴 사유를 저장한다. */
public interface UserDeleteReasonRecordRepository extends JpaRepository<UserDeleteReasonRecord, Long> {
}
