#!/bin/bash
# MySQL 공식 entrypoint는 초기 스크립트를 이름순으로 실행하고, 하나라도 실패하면 중단한다.
# 배포 스크립트가 운영자 파일을 01~98로 시작하는 .sql만 허용하므로 이 스크립트는 항상 마지막에 실행된다.
# 앞선 계정 생성과 덤프 적재가 모두 성공했을 때만 여기까지 오므로 완료 표식을 남긴다.
# 초기화가 중간에 끊기면 표식이 없어 healthcheck가 계속 실패하고, 앱은 불완전한 DB로 시작하지 않는다.
touch "${DATADIR:?}/.keepit-init-complete"
mysql_note "KEEPIT initialization completed"
