package com.keepit.user.entity;

import com.keepit.global.entity.BaseTimeEntity;
import com.keepit.region.entity.Region;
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

/**
 * 탈퇴 후에도 기존 거래는 옛 회원 ID를 참조한다. 재가입하면 새 회원 ID를 발급한다.
 */
@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 탈퇴 회원만 카카오 ID를 지울 수 있도록 상태별 필수 여부는 DB에서 검사한다.
	@Column(name = "kakao_id", unique = true, length = 64)
	private String kakaoId;

	@Column(length = 20)
	private String nickname;

	@Column(name = "profile_image_key")
	private String profileImageKey;

	@Column(length = 20)
	private String phone;

	// DB가 기본 지역을 채우는 읽기 전용 연관관계다. 새로 저장한 객체는 다시 조회할 때까지 region이 null이다.
	// 지역 수정 기능을 추가할 때 insertable = false와 updatable = false를 제거한다.
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "region_id", nullable = false, insertable = false, updatable = false)
	private Region region;

	// 등록 요청에서 확인한 두 필수 동의의 서버 시각을 저장한다.
	@Column(name = "terms_agreed_at")
	private LocalDateTime termsAgreedAt;

	@Column(name = "privacy_agreed_at")
	private LocalDateTime privacyAgreedAt;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private UserRole role;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 30)
	private UserStatus status;

	@Column(name = "suspend_reason")
	private String suspendReason;

	@Column(name = "suspended_at")
	private LocalDateTime suspendedAt;

	@Column(name = "suspended_until")
	private LocalDateTime suspendedUntil;

	@Column(name = "delete_reason")
	private String deleteReason;

	@Column(name = "deleted_at")
	private LocalDateTime deletedAt;

	@Builder
	private User(String kakaoId, String nickname, String phone, String profileImageKey, UserRole role) {
		this.kakaoId = kakaoId;
		this.nickname = nickname;
		this.phone = phone;
		this.profileImageKey = profileImageKey;
		this.role = role == null ? UserRole.USER : role;
		this.status = UserStatus.ACTIVE;
	}

	// 등록 토큰 발급 뒤 회원 상태나 정보가 바뀌었는지 확인한다.
	public String registrationContext() {
		return status + ":" + getUpdatedAt();
	}

	public void completeProfile(String nickname, String phone, String profileImageKey) {
		// 가입 시 제출한 프로필을 저장한다.
		this.nickname = nickname;
		this.phone = phone;
		this.profileImageKey = profileImageKey;
	}

	public void updateProfile(String nickname, String phone, String profileImageKey) {
		// 요청에 포함된 프로필 값만 덮어쓰고 생략된 값은 유지한다.
		if (nickname != null) {
			this.nickname = nickname;
		}
		if (phone != null) {
			this.phone = phone;
		}
		if (profileImageKey != null) {
			this.profileImageKey = profileImageKey;
		}
	}

	// 같은 요청에서 확인한 두 동의에 하나의 시각을 기록한다.
	public void recordRequiredAgreements(LocalDateTime agreedAt) {
		this.termsAgreedAt = agreedAt;
		this.privacyAgreedAt = agreedAt;
	}

	// 로그인·재로그인 모두 DB에 저장된 두 필수값으로 화면을 결정한다.
	public boolean isProfileComplete() {
		return nickname != null && !nickname.isBlank() && phone != null && !phone.isBlank();
	}

}
