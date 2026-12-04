"""Check the review plan's safety boundaries without applying any resource changes.

Usage: terraform show -json review.tfplan | python ../../scripts/review_plan.py
"""

import json
import sys
from collections import Counter
from datetime import date
from pathlib import Path

plan = json.load(sys.stdin)
resources = {
    item["address"]: item
    for item in plan["planned_values"]["root_module"]["resources"]
}


def value(address):
    return resources[address]["values"]


def check(condition, message):
    if not condition:
        raise SystemExit(f"REVIEW FAILED: {message}")


# RDS에서 EC2 내부 MySQL 컨테이너로 전환할 때 삭제를 허용하는 리소스만 모아 둔다.
RDS_RETIREMENT = {
    "aws_db_instance.main",
    "aws_db_parameter_group.mysql",
    "aws_db_subnet_group.main",
    "aws_security_group.database",
    "aws_vpc_security_group_ingress_rule.mysql",
    "aws_route_table.database",
    "aws_route_table_association.database[0]",
    "aws_route_table_association.database[1]",
    "aws_subnet.database[0]",
    "aws_subnet.database[1]",
}

# 삭제·교체는 위 RDS 관련 리소스의 단순 삭제만 허용하고, 나머지는 생성·변경만 허용한다.
changes = [item for item in plan["resource_changes"] if item["mode"] == "managed"]
for item in changes:
    actions = item["change"]["actions"]
    if "delete" in actions:
        check(actions == ["delete"] and item["address"] in RDS_RETIREMENT, f"Unexpected delete or replace: {item['address']} {actions}")
check(plan["planned_values"]["outputs"]["deployment_account"]["value"] == "781953768324", "Unexpected deployment account")

# DB는 EC2 안의 컨테이너로만 운영한다.
check(not any(item["type"].startswith("aws_db_") for item in resources.values()), "RDS resources must not remain in the plan")

# EC2 사양·디스크 암호화·메타데이터 설정을 확인한다.
app = value("aws_instance.app")
check(app["instance_type"] == "t3.small" and app["root_block_device"][0]["volume_size"] == 20, "Review EC2 capacity and disk cost")
check(app["root_block_device"][0]["encrypted"], "EC2 EBS must be encrypted")
check(app["credit_specification"][0]["cpu_credits"] == "standard", "Prevent unreviewed EC2 surplus credit charges")
check(app["metadata_options"][0]["http_tokens"] == "required" and app["metadata_options"][0]["http_put_response_hop_limit"] == 2, "Container IAM credentials must use IMDSv2")

# MySQL 데이터 볼륨이 암호화되어 EC2와 같은 AZ에 붙고, 스냅샷 정책 대상인지 확인한다.
data = value("aws_ebs_volume.mysql_data")
check(data["encrypted"] and data["type"] == "gp3" and data["size"] == 10, "Review MySQL data volume encryption and cost")
check(data["availability_zone"] == value("aws_subnet.public")["availability_zone"], "MySQL data volume must be in the EC2 AZ")
check(value("aws_volume_attachment.mysql_data")["device_name"] == "/dev/sdf", "Deploy script expects the MySQL volume at /dev/sdf")
dlm = value("aws_dlm_lifecycle_policy.mysql_data")
check(dlm["state"] == "ENABLED", "MySQL volume snapshots must be enabled")
target_tags = dlm["policy_details"][0]["target_tags"]
check(all((data.get("tags") or {}).get(key) == tag for key, tag in target_tags.items()), "DLM must target the MySQL data volume tag")
check(dlm["policy_details"][0]["schedule"][0]["retain_rule"][0]["count"] == 7, "Review snapshot retention cost")

# 외부에는 개발 HTTP 포트만 열고 MySQL 포트는 열지 않는다.
ingress = [item for item in resources.values() if item["type"] == "aws_vpc_security_group_ingress_rule"]
check({item["values"]["from_port"] for item in ingress} == {80, 8080} and len(ingress) == 2, "Expected only dev HTTP on ports 80 and 8080")
# 시작 포트만 보면 80-3306 같은 범위 규칙도 통과하므로, 단일 TCP 포트 규칙인지 함께 확인한다.
check(all(item["values"]["ip_protocol"] == "tcp" and item["values"]["from_port"] == item["values"]["to_port"] for item in ingress), "Ingress rules must be single TCP ports")

# S3 비공개·버전 관리·삭제 보호를 확인한다.
public_access = value("aws_s3_bucket_public_access_block.files")
check(all(public_access[key] for key in ("block_public_acls", "block_public_policy", "ignore_public_acls", "restrict_public_buckets")), "S3 public access must be blocked")
check(value("aws_s3_bucket_versioning.files")["versioning_configuration"][0]["status"] == "Enabled", "S3 recovery versioning is required")
check(not value("aws_s3_bucket.files")["force_destroy"], "S3 must not delete objects automatically on destroy")

# 고정비 네트워크 서비스와 추가 인터넷 경로가 없는지 확인한다.
check(not any(item["type"] in {"aws_nat_gateway", "aws_lb"} for item in resources.values()), "Unreviewed fixed-cost network services")
# Elastic IP는 개발 EC2에 연결된 한 개만 허용한다. 연결하지 않고 보유만 해도 과금된다.
eips = [item for item in resources.values() if item["type"] == "aws_eip"]
check(len(eips) == 1 and eips[0]["values"]["domain"] == "vpc", "Expected exactly one VPC Elastic IP")
check("aws_eip_association.app" in resources, "The Elastic IP must be associated with the dev EC2")
check(app["associate_public_ip_address"], "Changing associate_public_ip_address replaces the EC2 instance")
check(len([item for item in resources.values() if item["type"] == "aws_route"]) == 1, "Only the public subnet may have an internet route")

# 동작별 변경 수를 세어 검토 문서를 만든다.
action_counts = Counter("+".join(item["change"]["actions"]) for item in changes if item["change"]["actions"] != ["no-op"])
counts = Counter(
    (item["type"], "+".join(item["change"]["actions"]))
    for item in changes if item["change"]["actions"] != ["no-op"]
)
lines = [
    "# Terraform 변경 계획 검토",
    "",
    f"검증일: {date.today().isoformat()}. 실제 계정 데이터 조회 후 생성한 plan을 분석했습니다.",
    "계획: **" + ", ".join(f"{action} {count}개" for action, count in sorted(action_counts.items())) + "**.",
    "**apply는 실행하지 않았습니다.** 데이터 조회와 로컬 파일 작성만 수행했습니다.",
    "",
    "- 계정: `781953768324`; 리전: `ap-northeast-2`",
    f"- EC2·MySQL 데이터 볼륨 가용 영역: `{data['availability_zone']}`",
    f"- EC2: `{app['instance_type']}`, AMI `{app['ami']}` (Canonical Ubuntu 24.04, x86_64)",
    "- 삭제는 RDS 관련 리소스로 제한되고, 계정·EC2·데이터 볼륨 암호화·스냅샷·포트·S3 접근·고정비 서비스 검사가 통과했습니다.",
    "- TCP 80·8080은 전체 IPv4에 열리는 개발용 HTTP 포트입니다. TLS 설정 전 실제 사용자 인증·개인정보를 전송하지 않습니다.",
    "- 현재 검증은 실제 EC2 재시작, 볼륨 마운트, MySQL 초기화, 앱 실행을 보장하지 않습니다.",
    "- 승인 후 최신 plan을 다시 검토하고 apply합니다. 이 문서는 특정 저장된 plan에 대한 배포 승인이 아닙니다.",
    "",
    "| 리소스 종류 | 동작 | 수 |",
    "| --- | --- | ---: |",
]
lines.extend(f"| `{kind}` | {action} | {count} |" for (kind, action), count in sorted(counts.items()))
destination = Path(__file__).resolve().parents[1] / "review/plan-summary.md"
destination.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"PASS: account, RDS-only deletes, encryption, snapshots, network and cost boundaries; {dict(action_counts)}")
