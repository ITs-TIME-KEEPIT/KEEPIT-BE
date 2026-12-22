package com.keepit.image.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.keepit.global.s3.FileUploader;
import com.keepit.image.repository.FileDeletionTaskRepository;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class FileDeletionRegistrationTest {

	@Test
	@DisplayName("저장한 파일 삭제 작업에 ID가 없으면 커밋 후 삭제를 등록하지 않는다")
	void rejectsSavedTaskWithoutId() {
		// 저장소가 새 작업에 ID를 부여하지 않고 반환하는 상황을 재현한다.
		var tasks = mock(FileDeletionTaskRepository.class);
		when(tasks.saveAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
		var service = new FileDeletionService(tasks, mock(FileUploader.class),
				mock(PlatformTransactionManager.class), Clock.systemUTC(), Runnable::run);

		// DB 없이도 ID 검증 실패 시 커밋 후 삭제가 예약되지 않는지 확인한다.
		TransactionSynchronizationManager.initSynchronization();
		try {
			assertThatThrownBy(() -> service.register(List.of("profiles/avatar.png")))
					.isInstanceOf(NullPointerException.class)
					.hasMessage("저장된 파일 삭제 작업의 ID가 없습니다");
			assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
		} finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}
}
