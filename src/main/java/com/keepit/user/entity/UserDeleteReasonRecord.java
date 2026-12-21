package com.keepit.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 탈퇴 사유를 회원과 연결하지 않도록 회원 ID와 생성·수정 시각을 기록하지 않는다. */
@Getter
@Entity
@Table(name = "user_delete_reasons")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserDeleteReasonRecord {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 사유를 선택한 경우에만 기록을 만들므로 코드는 필수다.
	@Column(name = "reason_code", nullable = false, length = 50)
	private String reasonCode;

	// 기타 사유를 선택하고 내용을 입력한 경우에만 상세 문구가 남는다.
	@Column(name = "reason_detail", length = 500)
	private String reasonDetail;

	// 탈퇴 시각으로 회원을 추정하기 어렵도록 날짜만 남긴다.
	@Column(name = "deleted_on", nullable = false)
	private LocalDate deletedOn;

	// 회원 정보 없이 사유와 날짜만 받아 기록을 만든다.
	public UserDeleteReasonRecord(String reasonCode, String reasonDetail, LocalDate deletedOn) {
		this.reasonCode = reasonCode;
		this.reasonDetail = reasonDetail;
		this.deletedOn = deletedOn;
	}
}
