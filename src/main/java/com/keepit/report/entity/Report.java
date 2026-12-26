package com.keepit.report.entity;

import com.keepit.global.entity.BaseTimeEntity;
import com.keepit.rental.entity.Rental;
import com.keepit.report.exception.ReportErrorCode;
import com.keepit.report.exception.ReportException;
import com.keepit.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.util.StringUtils;

/**
 * 대여 건에 대한 신고 (파손·지연·노쇼 등).
 */
@Getter
@Entity
@Table(name = "reports")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Report extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "rental_id", nullable = false)
	private Rental rental;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "reporter_id", nullable = false)
	private User reporter;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private ReportType type;

	/** 어디에 어떤 문제가 있는지 적은 상세 내용. 화면에서 선택 항목이라 비어 있을 수 있다(V10). */
	@Column(columnDefinition = "TEXT")
	private String content;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private ReportStatus status;

	@Column(name = "admin_note", columnDefinition = "TEXT")
	private String adminNote;

	@Column(name = "resolved_at")
	private LocalDateTime resolvedAt;

	/** 접수된 신고는 운영자가 보기 전이므로 처리 상태를 접수(RECEIVED)로 시작한다. */
	@Builder
	private Report(Rental rental, User reporter, ReportType type, String content) {
		this.rental = rental;
		this.reporter = reporter;
		this.type = type;
		this.content = content;
		this.status = ReportStatus.RECEIVED;
	}

	/**
	 * 운영자가 처리 상태를 옮긴다. 접수 → 검토 중 → 종결 한 방향으로만 간다.
	 *
	 * <p>상태를 바꿀 수 있는지는 엔티티가 판단한다. 종결 시각을 함께 남기는 이유는
	 * 탈퇴 차단이 언제 풀렸는지 나중에 확인할 수 있어야 하기 때문이다.
	 *
	 * @param adminNote 처리 메모. 비어 있으면 이전 메모를 그대로 둔다
	 */
	public void moveTo(ReportStatus next, String adminNote, LocalDateTime now) {
		// 되돌리거나 건너뛰는 전이는 엔티티에서 막는다.
		if (next == null || !this.status.canMoveTo(next)) {
			throw new ReportException(ReportErrorCode.REPORT_STATUS_NOT_CHANGEABLE);
		}
		this.status = next;

		// 메모를 안 보낸 요청이 앞서 적어 둔 메모를 지우지 않게 한다.
		if (StringUtils.hasText(adminNote)) {
			this.adminNote = adminNote.strip();
		}

		// 종결한 시점만 남긴다. 검토 중으로 옮길 때는 아직 끝난 게 아니다.
		if (next == ReportStatus.RESOLVED) {
			this.resolvedAt = now;
		}
	}

}
