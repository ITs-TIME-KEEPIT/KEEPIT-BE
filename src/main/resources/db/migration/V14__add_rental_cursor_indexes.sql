-- 내 거래 내역(MYP-601)을 거래 id 커서로 끊어 읽는다.
-- 기존 (borrower_id, status) · (owner_id, status) 인덱스는 한 사람 안에서 상태 순으로 늘어서 있어,
-- "내 거래를 id 내림차순으로 20건"을 물으면 읽은 뒤 다시 정렬해야 한다.
-- 사람 + id 순서 인덱스를 따로 둬서 필요한 20건만 바로 훑고 멈추게 한다(알림·푸시 기기와 같은 방식).
ALTER TABLE rentals
    ADD INDEX idx_rentals_borrower_id (borrower_id, id),
    ADD INDEX idx_rentals_owner_id (owner_id, id);
