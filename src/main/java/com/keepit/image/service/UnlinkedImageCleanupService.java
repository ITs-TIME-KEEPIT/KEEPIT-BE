package com.keepit.image.service;

import com.keepit.global.s3.FileUploader;
import com.keepit.image.entity.Image;
import com.keepit.image.repository.ImageRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 업로드 후 옷·거래 어디에도 연결되지 않은 이미지(linked_at NULL)를 정리한다(#72).
 *
 * <p>묶음마다 트랜잭션 안에서 대상 행을 잠그고 지운 뒤 커밋하고, 커밋이 끝난 다음에 저장소 파일을 지운다.
 * 파일 삭제가 실패해도 DB 행은 이미 지워졌으므로 로그만 남긴다(파일만 남는 쪽이 깨진 사진보다 안전하다).
 * 삭제한 옷의 사진·거래에 연결된 사진은 linked_at이 채워져 있어 대상이 아니다.
 */
@Slf4j
@Service
public class UnlinkedImageCleanupService {

	/** 업로드 후 이 시간이 지나도 연결되지 않으면 정리한다. 등록·체크포인트 화면에서 사진을 들고 있을 시간을 넉넉히 둔다. */
	static final Duration GRACE_PERIOD = Duration.ofHours(24);
	/** 한 트랜잭션에서 지울 최대 개수. 잠금 시간과 IN 절 크기를 줄인다. */
	static final int BATCH_SIZE = 500;
	/** 한 번 실행에서 처리할 최대 묶음 수. 남은 대상은 다음 실행 때 이어서 지운다. */
	static final int MAX_BATCHES = 20;

	private final ImageRepository imageRepository;
	private final FileUploader fileUploader;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;
	private final int batchSize;
	private final int maxBatches;

	@Autowired
	public UnlinkedImageCleanupService(ImageRepository imageRepository, FileUploader fileUploader,
			PlatformTransactionManager transactionManager, Clock clock) {
		this(imageRepository, fileUploader, transactionManager, clock, BATCH_SIZE, MAX_BATCHES);
	}

	/** 테스트에서 묶음 크기·묶음 수를 줄일 때만 쓴다. */
	UnlinkedImageCleanupService(ImageRepository imageRepository, FileUploader fileUploader,
			PlatformTransactionManager transactionManager, Clock clock, int batchSize, int maxBatches) {
		this.imageRepository = imageRepository;
		this.fileUploader = fileUploader;
		this.clock = clock;
		this.batchSize = batchSize;
		this.maxBatches = maxBatches;
		// 잠금 조회가 조건에 맞지 않는 행의 잠금을 바로 풀도록 READ_COMMITTED로 연다(#52 삭제와 같은 격리 수준)
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
	}

	public Result cleanUp() {
		// 기준 시각: 서버 수신 시각이 이보다 이른 미연결 이미지가 대상(정확히 24시간 된 이미지는 남긴다)
		LocalDateTime cutoff = LocalDateTime.now(clock).minus(GRACE_PERIOD);

		int deletedCount = 0;
		int fileFailureCount = 0;
		int batchCount = 0;
		while (batchCount < maxBatches) {
			// 행 삭제는 묶음마다 커밋한다. 커밋 전에 파일을 지우면 롤백 때 행만 남고 파일이 사라진다
			List<String> keys = transactionTemplate.execute(status -> deleteBatch(cutoff));
			batchCount++;

			// 커밋이 끝난 행의 파일만 지운다
			deletedCount += keys.size();
			fileFailureCount += deleteFiles(keys);

			// 묶음이 덜 찼으면 남은 대상이 없다
			if (keys.size() < batchSize) {
				break;
			}
		}
		return new Result(deletedCount, fileFailureCount, batchCount);
	}

	/** 한 묶음의 대상 행을 잠그고 지운 뒤, 지운 행의 파일 키를 돌려준다. 트랜잭션 안에서 불린다. */
	private List<String> deleteBatch(LocalDateTime cutoff) {
		// 대상 조회: 행을 잠가 그 사이 연결(ImageRepository.link)이 끼어들지 못하게 한다.
		// 연결이 먼저 잠갔다면 커밋을 기다린 뒤 최신 값을 다시 읽어 연결된 행은 빠진다
		List<Image> targets = imageRepository.findUnlinkedReceivedBefore(cutoff, PageRequest.of(0, batchSize));
		if (targets.isEmpty()) {
			return List.of();
		}

		// 삭제: 잠근 행이라 바뀌지 않았어야 한다. 수가 다르면 묶음 전체를 롤백해 파일을 지우지 않는다
		List<Long> ids = targets.stream().map(Image::getId).toList();
		int deleted = imageRepository.deleteUnlinkedByIds(ids);
		if (deleted != ids.size()) {
			throw new IllegalStateException("미연결 이미지 삭제 수가 잠근 수와 다릅니다: locked=" + ids.size()
					+ ", deleted=" + deleted);
		}
		return targets.stream().map(Image::getImageKey).toList();
	}

	/** 파일을 하나씩 지우고 실패한 개수를 돌려준다. 하나가 실패해도 나머지는 계속 지운다. */
	private int deleteFiles(List<String> keys) {
		int failures = 0;
		for (String key : keys) {
			try {
				fileUploader.delete(key);
			} catch (RuntimeException exception) {
				failures++;
				log.warn("미연결 이미지 파일 삭제 실패(DB 행은 삭제됨): key={}", key, exception);
			}
		}
		return failures;
	}

	/**
	 * @param deletedCount     지운 DB 행 수
	 * @param fileFailureCount 행은 지웠지만 파일 삭제에 실패한 수
	 * @param batchCount       실행한 묶음 수
	 */
	public record Result(int deletedCount, int fileFailureCount, int batchCount) {
	}

}
