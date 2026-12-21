package com.keepit.user.service;

import static com.keepit.auth.exception.AuthErrorCode.INVALID_NICKNAME;
import static com.keepit.auth.exception.AuthErrorCode.INVALID_SIGNUP_TOKEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.keepit.auth.service.LoginTokenService;
import com.keepit.global.exception.BaseException;
import com.keepit.global.security.jwt.JwtTokenProvider;
import com.keepit.image.service.ImageFileStorage;
import com.keepit.user.entity.User;
import com.keepit.user.entity.UserStatus;
import com.keepit.user.fixture.DeletedUserFixture;
import com.keepit.user.repository.ProfileQueryRepository;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ProfileServiceRegistrationTest {

	private final UserRepository users = mock(UserRepository.class);
	private final JwtTokenProvider jwt = mock(JwtTokenProvider.class);
	private final LoginTokenService loginTokens = mock(LoginTokenService.class);
	private final ImageFileStorage storage = mock(ImageFileStorage.class);
	private final ProfileService registration = new ProfileService(
			jwt, users, loginTokens, storage,
			Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), mock(ProfileQueryRepository.class));

	@Test
	@DisplayName("탈퇴하지 않은 미등록 회원도 가입 토큰의 등록 정보가 다르면 AUTH_401_2로 거절한다")
	void rejectsStaleRegistrationContextForActiveMember() {
		// 탈퇴 행 복구 분기를 없애도 기존 가입 토큰의 등록 정보 검사는 유지한다.
		User pending = User.builder().kakaoId("83080014").build();
		when(jwt.readSignupIdentity("stale-signup"))
				.thenReturn(Optional.of(new JwtTokenProvider.SignupIdentity(84L, "ACTIVE:2026-01-01T00:00")));
		when(users.lockById(84L)).thenReturn(Optional.of(pending));

		// 토큰 발급 후 등록 정보가 바뀌었으면 프로필과 세션을 만들지 않는다.
		BaseException exception = assertThrows(BaseException.class, () -> registration.register(
				"Bearer stale-signup", "등록시도", "01012345678", true, true, null));
		assertThat(exception.getResponseCode()).isEqualTo(INVALID_SIGNUP_TOKEN);
		assertThat(pending.isProfileComplete()).isFalse();
		verify(users).lockById(84L);
		verifyNoMoreInteractions(users);
		verifyNoInteractions(loginTokens, storage);
	}

	@Test
	@DisplayName("가입 토큰의 등록 정보가 일치해도 잠근 회원이 탈퇴 상태라면 AUTH_401_2로 거절한다")
	void rejectsDeletedMemberEvenWithMatchingRegistrationContext() {
		// 등록 정보 불일치로 먼저 거절되지 않도록 탈퇴 행과 같은 값을 토큰에 넣는다.
		LocalDateTime deletedAt = LocalDateTime.of(2026, 12, 20, 12, 0);
		User deleted = DeletedUserFixture.deletedUser(83L, deletedAt);
		when(jwt.readSignupIdentity("old-signup"))
				.thenReturn(Optional.of(new JwtTokenProvider.SignupIdentity(83L, deleted.registrationContext())));
		when(users.lockById(83L)).thenReturn(Optional.of(deleted));
		when(loginTokens.issue(deleted)).thenReturn(new LoginTokenService.Tokens("access", "refresh"));

		// 유효한 프로필과 동의를 제출해도 기존 회원을 복구하거나 세션을 발급할 수 없다.
		BaseException exception = assertThrows(BaseException.class, () -> registration.register(
				"Bearer old-signup", "복구시도", "01012345678", true, true, null));
		assertThat(exception.getResponseCode()).isEqualTo(INVALID_SIGNUP_TOKEN);
		assertThat(deleted.getStatus()).isEqualTo(UserStatus.DELETED);
		assertThat(deleted.getDeletedAt()).isEqualTo(deletedAt);
		assertThat(deleted.getNickname()).isNull();
		assertThat(deleted.getPhone()).isNull();
		assertThat(deleted.getTermsAgreedAt()).isNull();
		assertThat(deleted.getPrivacyAgreedAt()).isNull();
		verify(users).lockById(83L);
		verifyNoMoreInteractions(users);
		verifyNoInteractions(loginTokens, storage);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   ", "가", "가 나", "Café", "\t가나"})
	void invalidNicknameSkipsRepositoryLookup(String nickname) {
		BaseException exception = assertThrows(BaseException.class, () -> registration.checkNicknameAvailability(nickname));

		assertThat(exception.getResponseCode()).isEqualTo(INVALID_NICKNAME);
		verifyNoInteractions(users);
	}

	@ParameterizedTest
	@CsvSource({"0, true", "1, false"})
	void availabilityLooksUpNormalizedNicknameOnce(int exists, boolean available) {
		when(users.nicknameExists("힣Z")).thenReturn(exists);

		assertThat(registration.checkNicknameAvailability("  힣Z  ").available()).isEqualTo(available);
		verify(users).nicknameExists("힣Z");
		verifyNoMoreInteractions(users);
	}
}
