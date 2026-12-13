package com.keepit.user.service;

import static com.keepit.auth.exception.AuthErrorCode.INVALID_NICKNAME;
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
import com.keepit.user.repository.ProfileQueryRepository;
import com.keepit.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ProfileServiceRegistrationTest {

	private final UserRepository users = mock(UserRepository.class);
	private final ProfileService registration = new ProfileService(
			mock(JwtTokenProvider.class), users, mock(LoginTokenService.class), mock(ImageFileStorage.class),
			Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), mock(ProfileQueryRepository.class));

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
