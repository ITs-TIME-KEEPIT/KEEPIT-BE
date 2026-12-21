package com.keepit.user.fixture;

import static org.assertj.core.api.Assertions.assertThat;

import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** 탈퇴 API를 호출하지 않는 테스트에서도 개인정보가 지워진 회원을 준비한다. */
public final class DeletedUserFixture {

	private DeletedUserFixture() {
	}

	public static void markDeleted(JdbcTemplate jdbc, Long userId) {
		// CHECK가 중간 상태를 거절하므로 상태와 개인정보, 권한을 한 번에 바꾼다.
		int updated = jdbc.update("""
				UPDATE users
				SET status = 'DELETED', deleted_at = NOW(6), updated_at = NOW(6),
				    kakao_id = NULL, nickname = NULL, phone = NULL, profile_image_key = NULL,
				    terms_agreed_at = NULL, privacy_agreed_at = NULL, delete_reason = NULL,
				    suspend_reason = NULL, suspended_at = NULL, suspended_until = NULL,
				    role = 'USER', region_id = DEFAULT
				WHERE id = ?
				""", userId);
		assertThat(updated).isOne();

		// 재가입 테스트에서 이전 기기의 로그인 세션이 남지 않도록 정리한다.
		jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
	}

	public static User deletedUser(Long userId, LocalDateTime deletedAt) {
		// DB를 쓰지 않는 단위 테스트에서는 개인정보가 없는 기본 USER에 식별자와 탈퇴 상태만 채운다.
		User user = User.builder().build();
		ReflectionTestUtils.setField(user, "id", userId);
		ReflectionTestUtils.setField(user, "status", UserStatus.DELETED);
		ReflectionTestUtils.setField(user, "deletedAt", deletedAt);
		return user;
	}
}
