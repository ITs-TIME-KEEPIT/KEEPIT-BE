-- V3 시드의 서울 마포구(ID 14)를 기본 지역으로 지정하고 기존 회원에도 적용한다.
ALTER TABLE users
    ADD COLUMN region_id INT NOT NULL DEFAULT 14 AFTER phone,
    ADD CONSTRAINT fk_users_region_id FOREIGN KEY (region_id) REFERENCES regions (id);
