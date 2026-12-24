package com.keepit.notification.entity;

import com.keepit.global.entity.BaseTimeEntity;
import com.keepit.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "push_devices")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PushDevice extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 현재 푸시를 받을 회원을 연결한다.
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private User user;

	// 같은 토큰은 한 행만 보관하고 마지막 등록 시각을 함께 기록한다.
	@Column(nullable = false, length = 2048, unique = true)
	private String token;

	@Column(name = "last_registered_at", nullable = false)
	private LocalDateTime lastRegisteredAt;

	// 최초 등록 시 회원과 토큰, 등록 시각을 함께 설정한다.
	public static PushDevice create(User user, String token, LocalDateTime registeredAt) {
		PushDevice device = new PushDevice();
		device.user = user;
		device.token = token;
		device.lastRegisteredAt = registeredAt;
		return device;
	}
}
