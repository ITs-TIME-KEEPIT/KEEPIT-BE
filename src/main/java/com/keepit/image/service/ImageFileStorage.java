package com.keepit.image.service;

import com.keepit.global.s3.FileUploader;
import com.keepit.image.exception.ImageErrorCode;
import com.keepit.image.exception.ImageException;
import com.keepit.image.support.ImageFormat;
import java.io.IOException;
import java.io.InputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Component
@RequiredArgsConstructor
public class ImageFileStorage {

	private final FileUploader uploader;

	public String store(MultipartFile file, String directory) {
		// 옷과 프로필 사진은 업로드 전에 파일 앞부분의 형식과 확장자를 검사한다.
		if (file == null || file.isEmpty()) {
			throw new ImageException(ImageErrorCode.IMAGE_FILE_REQUIRED);
		}
		ImageFormat format = detectFormat(file);
		if (!format.matchesExtension(file.getOriginalFilename())) {
			throw new ImageException(ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT);
		}

		// 저장소 구현의 실패를 공통 이미지 오류로 변환한다.
		String key;
		try {
			key = uploader.upload(file, directory);
		} catch (RuntimeException exception) {
			throw new ImageException(ImageErrorCode.IMAGE_UPLOAD_FAILED, exception);
		}

		// 파일 저장 뒤 DB 커밋이 실패하면 해당 요청이 올린 파일만 정리한다.
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					if (status == STATUS_ROLLED_BACK) {
						try {
							uploader.delete(key);
						} catch (RuntimeException exception) {
							log.warn("롤백된 업로드 파일 삭제 실패: key={}", key, exception);
						}
					}
				}
			});
		}
		return key;
	}

	public void deleteAfterCommit(String key) {
		// 트랜잭션 동기화가 없으면 기다릴 커밋이 없으므로 바로 삭제한다.
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			deleteFile(key);
			return;
		}

		// 새 키가 커밋된 뒤에만 기존 키의 파일을 삭제한다.
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				deleteFile(key);
			}
		});
	}

	private void deleteFile(String key) {
		// 파일 삭제에 실패해도 요청을 실패로 바꾸지 않고 해당 키를 경고 로그에 남긴다.
		try {
			uploader.delete(key);
		} catch (RuntimeException exception) {
			log.warn("이전 이미지 파일 삭제 실패: key={}", key, exception);
		}
	}

	/** 파일 전체가 아니라 판별에 필요한 앞부분만 읽는다. */
	private static ImageFormat detectFormat(MultipartFile file) {
		try (InputStream inputStream = file.getInputStream()) {
			return ImageFormat.detect(inputStream)
					.orElseThrow(() -> new ImageException(ImageErrorCode.UNSUPPORTED_IMAGE_FORMAT));
		} catch (IOException exception) {
			throw new ImageException(ImageErrorCode.IMAGE_UPLOAD_FAILED, exception);
		}
	}

	public String getUrl(String key) {
		return uploader.getUrl(key);
	}

}
