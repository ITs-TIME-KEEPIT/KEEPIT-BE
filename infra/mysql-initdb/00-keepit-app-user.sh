#!/bin/bash
# 배포 스크립트가 /opt/keepit/initdb에 복사하고, MySQL 공식 entrypoint가 최초 초기화 때 source로 실행한다.
# 공식 entrypoint는 MYSQL_PASSWORD를 이스케이프하지 않고 CREATE USER에 넣으므로, 앱 계정은 여기서 직접 만든다.

# 계정 정보가 비어 있으면 초기화를 중단한다. 완료 표식이 남지 않아 healthcheck가 계속 실패한다.
if [[ -z "${KEEPIT_DB_USERNAME:-}" || -z "${KEEPIT_DB_PASSWORD:-}" ]]; then
  mysql_error "KEEPIT_DB_USERNAME and KEEPIT_DB_PASSWORD must be set"
fi

# MySQL 문자열 리터럴 안에서 원문이 그대로 유지되도록 백슬래시와 작은따옴표를 이스케이프한다.
# $(...)는 값 끝의 줄바꿈을 지우므로 쓰지 않고, 매개변수 치환만으로 변수에 바로 담는다.
keepit_user=${KEEPIT_DB_USERNAME//\\/\\\\}
keepit_user=${keepit_user//\'/\\\'}
keepit_password=${KEEPIT_DB_PASSWORD//\\/\\\\}
keepit_password=${keepit_password//\'/\\\'}

# 앱 계정을 만들고 keepit DB 권한만 부여한다.
mysql_note "Creating application user"
docker_process_sql --database=mysql <<<"CREATE USER '${keepit_user}'@'%' IDENTIFIED BY '${keepit_password}'; GRANT ALL ON \`keepit\`.* TO '${keepit_user}'@'%';"
unset keepit_user keepit_password
