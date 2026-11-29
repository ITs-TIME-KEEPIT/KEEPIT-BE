# Terraform 변경 계획 검토

검증일: 2026-11-28. 실제 계정 데이터 조회 후 생성한 plan을 분석했습니다.
계획: **create 5개, delete 10개, update 3개**.
**apply는 실행하지 않았습니다.** 데이터 조회와 로컬 파일 작성만 수행했습니다.

- 계정: `781953768324`; 리전: `ap-northeast-2`
- EC2·MySQL 데이터 볼륨 가용 영역: `ap-northeast-2a`
- EC2: `t3.small`, AMI `ami-0e0eaae1fc96ade32` (Canonical Ubuntu 24.04, x86_64)
- 삭제는 RDS 관련 리소스로 제한되고, 계정·EC2·데이터 볼륨 암호화·스냅샷·포트·S3 접근·고정비 서비스 검사가 통과했습니다.
- TCP 80·8080은 전체 IPv4에 열리는 개발용 HTTP 포트입니다. TLS 설정 전 실제 사용자 인증·개인정보를 전송하지 않습니다.
- 현재 검증은 실제 EC2 재시작, 볼륨 마운트, MySQL 초기화, 앱 실행을 보장하지 않습니다.
- 승인 후 최신 plan을 다시 검토하고 apply합니다. 이 문서는 특정 저장된 plan에 대한 배포 승인이 아닙니다.

| 리소스 종류 | 동작 | 수 |
| --- | --- | ---: |
| `aws_db_instance` | delete | 1 |
| `aws_db_parameter_group` | delete | 1 |
| `aws_db_subnet_group` | delete | 1 |
| `aws_dlm_lifecycle_policy` | create | 1 |
| `aws_ebs_volume` | create | 1 |
| `aws_iam_role` | create | 1 |
| `aws_iam_role_policy` | update | 1 |
| `aws_iam_role_policy_attachment` | create | 1 |
| `aws_instance` | update | 1 |
| `aws_route_table` | delete | 1 |
| `aws_route_table_association` | delete | 2 |
| `aws_security_group` | delete | 1 |
| `aws_subnet` | delete | 2 |
| `aws_volume_attachment` | create | 1 |
| `aws_vpc_security_group_egress_rule` | update | 1 |
| `aws_vpc_security_group_ingress_rule` | delete | 1 |
