-- 가입 시 서버가 확인한 필수 동의 시각을 저장한다. 동의 전에는 NULL이다.
ALTER TABLE users
    ADD COLUMN terms_agreed_at   DATETIME(6) NULL AFTER phone,
    ADD COLUMN privacy_agreed_at DATETIME(6) NULL AFTER terms_agreed_at;
