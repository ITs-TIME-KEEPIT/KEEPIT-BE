-- 문제 신고(TRD-580)에서 상세 내용은 선택 항목이므로 미입력과 빈 값을 구분할 수 있게 NULL을 허용한다.
ALTER TABLE reports MODIFY content TEXT NULL;
