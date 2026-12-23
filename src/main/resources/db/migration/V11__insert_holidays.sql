-- 연휴 택배 안내(RENT-410)에 쓰는 연휴 시드
--  - 담는 건 "쉬는 날"이 아니라 택배가 밀리는 구간이다. 달력에 빨간 날을 칠하는 공휴일은 PublicHolidayCalendar가 들고 있다
--  - 기간은 대체공휴일까지 포함한다. 택배는 대체공휴일에도 쉬기 때문이다
--  - delivery_cutoff_date(택배 접수 마감일)는 택배사가 연휴 전에 공지하는 값이라 지금은 비워 둔다.
--    공지가 나오면 UPDATE 한 줄로 채운다. 비어 있으면 화면이 그 줄을 숨긴다
--  - 출시(2027-01) 뒤 처음 걸리는 두 연휴만 넣는다. 그다음 연휴는 그때 추가한다

INSERT INTO holidays (name, start_date, end_date, delivery_cutoff_date, created_at, updated_at) VALUES
    ('설날 연휴', '2027-02-06', '2027-02-09', NULL, NOW(6), NOW(6)),
    ('추석 연휴', '2027-09-14', '2027-09-16', NULL, NOW(6), NOW(6));
