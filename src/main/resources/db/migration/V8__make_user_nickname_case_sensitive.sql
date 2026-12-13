-- 빈 닉네임은 계속 허용하고 앞뒤 공백을 제거한 닉네임의 대소문자를 구분하도록 인덱스에서만 이진 정렬 규칙을 쓴다.
ALTER TABLE users
    DROP INDEX uk_users_nickname,
    ADD UNIQUE INDEX uk_users_nickname
        (((CASE WHEN OCTET_LENGTH(TRIM(nickname)) > 0 THEN TRIM(nickname) ELSE NULL END) COLLATE utf8mb4_0900_bin));
