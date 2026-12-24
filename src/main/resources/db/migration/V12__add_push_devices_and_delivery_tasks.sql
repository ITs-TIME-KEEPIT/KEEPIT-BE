-- FCM 등록 토큰 하나는 한 행만 두고, 대소문자까지 구분해 비교한다.
CREATE TABLE push_devices (
    id                 BIGINT        NOT NULL AUTO_INCREMENT,
    user_id            BIGINT        NOT NULL,
    token              VARCHAR(2048) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    last_registered_at DATETIME(6)   NOT NULL,
    created_at         DATETIME(6)   NOT NULL,
    updated_at         DATETIME(6)   NOT NULL,
    CONSTRAINT pk_push_devices PRIMARY KEY (id),
    CONSTRAINT uk_push_devices_token UNIQUE (token),
    CONSTRAINT fk_push_devices_user_id FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX idx_push_devices_user_id (user_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin;

-- 알림 한 건을 기기별 작업으로 나눠 기기마다 결과와 재시도 시각을 따로 관리한다.
CREATE TABLE push_delivery_tasks (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    notification_id BIGINT      NOT NULL,
    push_device_id  BIGINT      NOT NULL,
    attempt_count   INT         NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    stopped_at      DATETIME(6) NULL,
    last_error_code VARCHAR(50) NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    CONSTRAINT pk_push_delivery_tasks PRIMARY KEY (id),
    CONSTRAINT uk_push_delivery_tasks_notification_device UNIQUE (notification_id, push_device_id),
    CONSTRAINT fk_push_delivery_tasks_notification_id FOREIGN KEY (notification_id)
        REFERENCES notifications (id) ON DELETE CASCADE,
    CONSTRAINT fk_push_delivery_tasks_push_device_id FOREIGN KEY (push_device_id)
        REFERENCES push_devices (id) ON DELETE CASCADE,
    CONSTRAINT ck_push_delivery_tasks_attempt_count CHECK (attempt_count >= 0),
    INDEX idx_push_delivery_tasks_next_attempt (stopped_at, next_attempt_at, id),
    INDEX idx_push_delivery_tasks_push_device (push_device_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin;

-- 알림 목록을 회원별로 마지막 알림 ID보다 작은 순서로 이어서 조회한다.
ALTER TABLE notifications ADD INDEX idx_notifications_user_id_id (user_id, id);
