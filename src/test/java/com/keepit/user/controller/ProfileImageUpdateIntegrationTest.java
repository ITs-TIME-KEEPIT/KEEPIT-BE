package com.keepit.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.keepit.TestcontainersConfiguration;
import com.keepit.auth.service.KakaoMemberService;
import com.keepit.global.s3.LocalFileUploader;
import com.keepit.user.entity.User;
import com.keepit.user.repository.UserRepository;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ProfileImageUpdateIntegrationTest {

	private static final String PATH = "/api/v1/users/me";
	private static final String NICKNAME = "사진회원";
	private static final String PHONE = "01012345678";
	private static final String NEW_PHONE = "00123456789";
	private static final Path IMAGE_DIRECTORY = Path.of("build", "local-images");

	@Autowired private MockMvc mvc;
	@Autowired private UserRepository users;
	@Autowired private KakaoMemberService members;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private DataSource dataSource;
	@MockitoSpyBean private LocalFileUploader uploader;

	private final List<Long> createdUserIds = new ArrayList<>();
	private final List<String> storedFileKeys = new ArrayList<>();

	@BeforeEach
	void trackActualUploads() {
		// 실제 업로드를 실행하고 생성된 파일 키를 기록해 롤백 뒤에도 확인할 수 있게 한다.
		doAnswer(this::saveAndRecordFile).when(uploader).upload(any(), eq("profiles"));
	}

	@AfterEach
	void removeCreatedRowsAndFiles() throws IOException {
		// 테스트가 실제로 저장한 파일만 지운다. 실패를 재현하며 남겨진 파일도 정리한다.
		for (String key : storedFileKeys) {
			Files.deleteIfExists(filePath(key));
		}

		// 회원을 참조하는 행부터 삭제해 커밋한 테스트 데이터를 정리한다.
		for (Long userId : createdUserIds) {
			jdbc.update("DELETE FROM images WHERE uploader_id = ?", userId);
			jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
			jdbc.update("DELETE FROM users WHERE id = ?", userId);
		}
	}

	@Test
	@DisplayName("사진을 교체하면 세 응답이 새 사진을 가리키고 커밋 후 옛 파일이 삭제된다")
	void replacesPhotoAndDeletesPreviousFileAfterCommit() throws Exception {
		// 옛 사진이 실제로 있는 회원을 준비하고 삭제 호출 시점에 별도 DB 연결로 저장 키를 확인한다.
		Profile profile = createProfileWithPhoto();
		long imageCount = imageCount();
		List<String> committedKeysAtDeletion = new ArrayList<>();
		doAnswer(invocation -> {
			committedKeysAtDeletion.add(readCommittedImageKey(profile.memberId()));
			return invocation.callRealMethod();
		}).when(uploader).delete(profile.oldKey());

		// 사진만 보내고 PATCH 응답이 실제로 생성된 새 키의 URL과 기존 텍스트를 담는지 확인한다.
		MockMultipartFile replacement = newPhoto();
		var patch = mvc.perform(updateRequest(profile).file(replacement))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"));
		String newKey = replacementKey(profile);
		String expectedUrl = photoUrl(newKey);
		patch.andExpect(jsonPath("$.data.profileImageUrl").value(expectedUrl))
				.andExpect(jsonPath("$.data.nickname").value(NICKNAME))
				.andExpect(jsonPath("$.data.phone").value(PHONE));

		// 본인과 다른 회원이 각각 새 GET 요청을 보내도 같은 새 사진을 조회한다.
		mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, profile.authorization()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profileImageUrl").value(expectedUrl))
				.andExpect(jsonPath("$.data.nickname").value(NICKNAME))
				.andExpect(jsonPath("$.data.phone").value(PHONE));
		saveMember("profile-image-viewer", "사진조회", null);
		mvc.perform(get("/api/v1/users/{userId}", profile.memberId())
						.header(HttpHeaders.AUTHORIZATION, authorizationFor("profile-image-viewer")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profileImageUrl").value(expectedUrl));

		// 새 파일과 회원 행은 남고 images 행 수는 그대로이며, 옛 파일은 새 키가 커밋된 뒤 사라진다.
		assertStoredProfile(profile, newKey, PHONE);
		assertThat(imageCount()).isEqualTo(imageCount);
		assertThat(Files.readAllBytes(filePath(newKey))).containsExactly(replacement.getBytes());
		assertThat(filePath(profile.oldKey())).doesNotExist();
		assertThat(committedKeysAtDeletion).containsExactly(newKey);
	}

	@Test
	@DisplayName("옛 사진 삭제가 실패해도 경고를 남기고 사진 교체는 성공한다")
	void keepsCommittedReplacementWhenPreviousFileDeletionFails(CapturedOutput output) throws Exception {
		// 교체는 실제로 저장하되 옛 파일을 지우는 호출에서만 저장소 오류를 발생시킨다.
		Profile profile = createProfileWithPhoto();
		doThrow(new IllegalStateException("옛 사진 삭제 테스트 오류")).when(uploader).delete(profile.oldKey());
		int outputBeforeRequest = output.getAll().length();

		// 삭제 오류가 응답을 실패로 바꾸지 않고 저장된 새 사진을 반환한다.
		var patch = mvc.perform(updateRequest(profile).file(newPhoto()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"));
		String newKey = replacementKey(profile);
		patch.andExpect(jsonPath("$.data.profileImageUrl").value(photoUrl(newKey)));

		// 삭제를 시도했고 경고가 남았으며 새 키와 두 파일은 그대로 남아 있다.
		assertStoredProfile(profile, newKey, PHONE);
		assertThat(filePath(newKey)).isRegularFile();
		assertThat(filePath(profile.oldKey())).isRegularFile();
		verify(uploader).delete(profile.oldKey());
		assertThat(output.getAll().substring(outputBeforeRequest)).containsPattern("(?m)\\bWARN\\b");
	}

	@Test
	@DisplayName("기존 사진이 없으면 새 사진을 저장하고 파일 삭제를 호출하지 않는다")
	void addsFirstPhotoWithoutCallingDelete() throws Exception {
		// 프로필은 완성됐지만 사진 키가 없는 회원을 준비한다.
		Profile profile = createProfile(null);

		// 사진을 한 번 저장하고 응답과 DB가 생성된 파일을 가리키는지 확인한다.
		var patch = mvc.perform(updateRequest(profile).file(newPhoto()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"));
		assertThat(storedFileKeys).hasSize(1);
		String newKey = storedFileKeys.get(0);
		patch.andExpect(jsonPath("$.data.profileImageUrl").value(photoUrl(newKey)));
		assertStoredProfile(profile, newKey, PHONE);
		assertThat(filePath(newKey)).isRegularFile();
		verify(uploader, never()).delete(any());
	}

	@Test
	@DisplayName("미선택 사진 파트와 전화번호를 보내면 전화번호만 바뀐다")
	void updatesOnlyPhoneWhenTheImagePartIsUnselected() throws Exception {
		// 기존 사진이 있는 회원과 파일명·내용이 모두 빈 사진 파트를 준비한다.
		Profile profile = createProfileWithPhoto();
		MockMultipartFile unselected = new MockMultipartFile("profileImage", "", "application/octet-stream", new byte[0]);

		// 전화번호만 저장되고 응답과 DB의 사진 키는 기존 파일을 계속 가리킨다.
		mvc.perform(updateRequest(profile).file(unselected).param("phone", NEW_PHONE))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("SUCCESS_200"))
				.andExpect(jsonPath("$.data.phone").value(NEW_PHONE))
				.andExpect(jsonPath("$.data.profileImageUrl").value(photoUrl(profile.oldKey())));
		assertStoredProfile(profile, profile.oldKey(), NEW_PHONE);
		assertOnlyPreviousFileRemains(profile);
	}

	@Test
	@DisplayName("파일명이 있는 빈 사진은 400 IMAGE_400_1을 반환하고 기존 프로필을 보존한다")
	void rejectsNamedEmptyPhoto() throws Exception {
		// 이름은 있지만 저장할 내용이 없는 사진을 선택한 경우를 재현한다.
		MockMultipartFile empty = new MockMultipartFile("profileImage", "empty.png", "image/png", new byte[0]);
		assertInvalidPhotoLeavesProfileUntouched(empty, "IMAGE_400_1");
	}

	@Test
	@DisplayName("실제 형식과 확장자가 다른 사진은 400 IMAGE_400_2를 반환하고 기존 프로필을 보존한다")
	void rejectsPhotoWithMismatchedExtension() throws Exception {
		// JPEG로 표시된 파일의 실제 내용은 정상 PNG로 채워 시그니처 검증을 유도한다.
		MockMultipartFile mismatch = new MockMultipartFile("profileImage", "mismatch.jpg", "image/jpeg", newPhoto().getBytes());
		assertInvalidPhotoLeavesProfileUntouched(mismatch, "IMAGE_400_2");
	}

	@Test
	@DisplayName("사진 업로드 뒤 닉네임이 충돌하면 새 파일만 삭제하고 기존 프로필과 옛 파일을 보존한다")
	void deletesOnlyTheNewFileAfterNicknameConflict() throws Exception {
		// 기존 사진을 가진 회원과 중복 닉네임을 점유한 다른 회원을 커밋한다.
		Profile profile = createProfileWithPhoto();
		Long otherId = saveMember("profile-image-conflict", "이미사용중", null);
		Map<String, Object> before = storedMember(profile.memberId());
		Map<String, Object> otherBefore = storedMember(otherId);

		// 새 사진과 전화번호를 함께 보내고 DB의 닉네임 고유 제약에서 실패하도록 한다.
		mvc.perform(updateRequest(profile).file(newPhoto()).param("nickname", "이미사용중").param("phone", NEW_PHONE))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("AUTH_409_2"));

		// 실제로 업로드한 키만 삭제됐으며 두 회원의 DB 값과 옛 파일은 그대로 남아 있다.
		String newKey = replacementKey(profile);
		verify(uploader).delete(newKey);
		verify(uploader, never()).delete(profile.oldKey());
		assertThat(filePath(newKey)).doesNotExist();
		assertThat(filePath(profile.oldKey())).isRegularFile();
		assertThat(storedMember(profile.memberId())).isEqualTo(before);
		assertThat(storedMember(otherId)).isEqualTo(otherBefore);
	}

	@Test
	@DisplayName("사진 키 길이 때문에 DB 저장이 실패하면 500을 반환하고 새 파일만 정리한다")
	void cleansUpNewPhotoAfterOtherDatabaseIntegrityErrors() throws Exception {
		// 실제 파일을 쓴 뒤 DB 컬럼 한도를 넘는 논리 키를 반환하고, 그 키의 삭제를 실제 파일에 연결한다.
		Profile profile = createProfileWithPhoto();
		Map<String, Object> before = storedMember(profile.memberId());
		String oversizedKey = "p".repeat(256);
		AtomicReference<String> backingFileKey = new AtomicReference<>();
		doAnswer(invocation -> {
			backingFileKey.set(saveAndRecordFile(invocation));
			return oversizedKey;
		}).when(uploader).upload(any(), eq("profiles"));
		doAnswer(invocation -> {
			Files.delete(filePath(backingFileKey.get()));
			return null;
		}).when(uploader).delete(oversizedKey);

		// 닉네임이 아닌 DB 무결성 오류는 닉네임 충돌로 바뀌지 않는다.
		mvc.perform(updateRequest(profile).file(newPhoto()).param("nickname", "새사진회원").param("phone", NEW_PHONE))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("GLOBAL_500"));

		// 실제 업로드한 새 파일에 대해 롤백 정리가 실행되고 회원 정보와 옛 파일을 보존한다.
		assertThat(backingFileKey.get()).isEqualTo(replacementKey(profile));
		verify(uploader).delete(oversizedKey);
		verify(uploader, never()).delete(profile.oldKey());
		assertThat(filePath(backingFileKey.get())).doesNotExist();
		assertThat(filePath(profile.oldKey())).isRegularFile();
		assertThat(storedMember(profile.memberId())).isEqualTo(before);
	}

	private void assertInvalidPhotoLeavesProfileUntouched(MockMultipartFile image, String errorCode) throws Exception {
		Profile profile = createProfileWithPhoto();
		Map<String, Object> before = storedMember(profile.memberId());

		// 사진 검증에 실패하면 함께 제출한 유효한 전화번호도 커밋되지 않는다.
		mvc.perform(updateRequest(profile).file(image).param("phone", NEW_PHONE))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value(errorCode));
		assertThat(storedMember(profile.memberId())).isEqualTo(before);
		assertOnlyPreviousFileRemains(profile);
	}

	private String saveAndRecordFile(InvocationOnMock invocation) throws Throwable {
		String key = (String) invocation.callRealMethod();
		storedFileKeys.add(key);
		assertThat(filePath(key)).isRegularFile();
		return key;
	}

	private Profile createProfileWithPhoto() throws IOException {
		return createProfile(uploader.upload(pngFile("old.png", Color.RED), "profiles"));
	}

	private Profile createProfile(String oldKey) {
		String kakaoId = "profile-image-update-member";
		Long memberId = saveMember(kakaoId, NICKNAME, oldKey);
		return new Profile(memberId, authorizationFor(kakaoId), oldKey);
	}

	private Long saveMember(String kakaoId, String nickname, String photoKey) {
		Long memberId = users.saveAndFlush(User.builder().kakaoId(kakaoId).nickname(nickname).phone(PHONE)
				.profileImageKey(photoKey).build()).getId();
		createdUserIds.add(memberId);
		return memberId;
	}

	private String authorizationFor(String kakaoId) {
		return "Bearer " + members.login(kakaoId).accessToken();
	}

	private MockMultipartHttpServletRequestBuilder updateRequest(Profile profile) {
		return multipart(HttpMethod.PATCH, PATH).header(HttpHeaders.AUTHORIZATION, profile.authorization());
	}

	private Map<String, Object> storedMember(Long memberId) {
		return jdbc.queryForMap("SELECT * FROM users WHERE id = ?", memberId);
	}

	private long imageCount() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM images", Long.class);
	}

	private String readCommittedImageKey(Long memberId) throws SQLException {
		// 트랜잭션에 묶인 JdbcTemplate 연결을 피해야 삭제 시점에 외부에서 보이는 값을 읽을 수 있다.
		try (var connection = dataSource.getConnection();
				var statement = connection.prepareStatement("SELECT profile_image_key FROM users WHERE id = ?")) {
			statement.setLong(1, memberId);
			try (var rows = statement.executeQuery()) {
				assertThat(rows.next()).isTrue();
				return rows.getString(1);
			}
		}
	}

	private void assertStoredProfile(Profile profile, String imageKey, String phone) {
		assertThat(storedMember(profile.memberId())).containsEntry("nickname", NICKNAME)
				.containsEntry("phone", phone).containsEntry("profile_image_key", imageKey);
	}

	private void assertOnlyPreviousFileRemains(Profile profile) {
		assertThat(storedFileKeys).containsExactly(profile.oldKey());
		assertThat(filePath(profile.oldKey())).isRegularFile();
		verify(uploader, never()).delete(any());
	}

	private String replacementKey(Profile profile) {
		assertThat(storedFileKeys).hasSize(2).startsWith(profile.oldKey()).doesNotHaveDuplicates();
		return storedFileKeys.get(1);
	}

	private static Path filePath(String key) {
		return IMAGE_DIRECTORY.resolve(key);
	}

	private static String photoUrl(String key) {
		return "/local-images/" + key;
	}

	private static MockMultipartFile newPhoto() throws IOException {
		return pngFile("new.png", Color.BLUE);
	}

	private static MockMultipartFile pngFile(String filename, Color color) throws IOException {
		BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
		image.setRGB(0, 0, color.getRGB());
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		ImageIO.write(image, "png", bytes);
		return new MockMultipartFile("profileImage", filename, "image/png", bytes.toByteArray());
	}

	private record Profile(Long memberId, String authorization, String oldKey) {}
}
