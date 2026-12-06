-- 옷 사진마다 선택 설명(최대 100자)을 저장한다(#50). 기존 사진은 설명 없음(NULL)으로 둔다.
ALTER TABLE clothing_photos
    ADD COLUMN description VARCHAR(100) NULL AFTER sort_order;
