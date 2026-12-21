-- 탈퇴 시 카카오 ID를 지우되 실제 ID의 중복을 막는 기존 UNIQUE는 유지한다.
ALTER TABLE users
    MODIFY kakao_id VARCHAR(64) NULL;

-- 파일 키의 대소문자를 구분하고 중단되지 않은 작업을 재시도 시각과 ID 순으로 찾는다.
CREATE TABLE file_deletion_tasks (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    image_key       VARCHAR(255) NOT NULL,
    attempt_count   INT          NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6)  NOT NULL,
    stopped_at      DATETIME(6)  NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NOT NULL,
    CONSTRAINT pk_file_deletion_tasks PRIMARY KEY (id),
    CONSTRAINT uk_file_deletion_tasks_image_key UNIQUE (image_key),
    INDEX idx_file_deletion_tasks_next_attempt (stopped_at, next_attempt_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin;

-- 기존 탈퇴 회원의 사진 키를 지우기 전에 대소문자가 완전히 같은 키만 중복으로 처리한다.
INSERT INTO file_deletion_tasks (image_key, attempt_count, next_attempt_at, stopped_at, created_at, updated_at)
SELECT DISTINCT profile_image_key COLLATE utf8mb4_0900_bin, 0, NOW(6), NULL, NOW(6), NOW(6)
FROM users
WHERE status = 'DELETED' AND profile_image_key IS NOT NULL AND TRIM(profile_image_key) <> '';

-- 탈퇴 API 도입 전에 수동으로 DELETED 처리한 행도 새 제약을 만족하도록 기존 탈퇴 시각은 보존하고 개인정보를 지운다.
UPDATE users
SET kakao_id = NULL, nickname = NULL, phone = NULL, profile_image_key = NULL,
    region_id = DEFAULT, role = 'USER', delete_reason = NULL, suspend_reason = NULL,
    suspended_at = NULL, suspended_until = NULL, terms_agreed_at = NULL, privacy_agreed_at = NULL,
    updated_at = NOW(6)
WHERE status = 'DELETED';

-- 탈퇴 회원만 카카오 ID를 비울 수 있고 개인정보와 관리자 권한은 남길 수 없다.
ALTER TABLE users
    ADD CONSTRAINT ck_users_kakao_id_by_status CHECK (
        (status = 'DELETED' AND kakao_id IS NULL)
        OR (status <> 'DELETED' AND kakao_id IS NOT NULL)),
    ADD CONSTRAINT ck_users_deleted_personal_data CHECK (
        status <> 'DELETED'
        OR (nickname IS NULL AND phone IS NULL AND profile_image_key IS NULL
            AND delete_reason IS NULL AND suspend_reason IS NULL
            AND suspended_at IS NULL AND suspended_until IS NULL
            AND terms_agreed_at IS NULL AND privacy_agreed_at IS NULL
            AND role = 'USER'));

-- 사유는 회원 ID 없이 날짜 단위로 저장하고 기타 사유에만 직접 입력을 허용한다.
CREATE TABLE user_delete_reasons (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    reason_code   VARCHAR(50)  NOT NULL,
    reason_detail VARCHAR(500) NULL,
    deleted_on    DATE         NOT NULL,
    CONSTRAINT pk_user_delete_reasons PRIMARY KEY (id),
    CONSTRAINT ck_user_delete_reasons_detail CHECK (reason_detail IS NULL OR reason_code = 'ETC')
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
