"""Deploy the checked-out Compose configuration to the single dev EC2 via SSM."""

import argparse
import base64
import json
import os
import re
import subprocess
import time
from pathlib import Path


DOTENV_KEY = "alias/keepit-dev-deploy-env"
DOTENV_CONTEXT = "Application=keepit-dev"
# DB_URL은 docker-compose.dev.yml에서 MySQL 컨테이너 주소로 고정한다.
REQUIRED_ENV = (
    "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET", "AWS_REGION", "AWS_S3_BUCKET",
    "KAKAO_ADMIN_KEY",
    # 서비스 계정 키 JSON 전체. 빠지면 푸시가 꺼진 채 배포되므로 필수로 검사한다.
    "FIREBASE_SERVICE_ACCOUNT",
)
# Terraform aws_volume_attachment.mysql_data의 장치 이름과 EC2 안의 마운트 위치.
MYSQL_DEVICE_NAME = "/dev/sdf"
MYSQL_MOUNT = "/srv/keepit/mysql-volume"
OPTIONAL_ENV = ("KAKAO_APP_ID",)


def aws(*arguments: str, input_text: str | None = None) -> str:
    result = subprocess.run(
        ["aws", *arguments], input=input_text, check=True, encoding="utf-8", capture_output=True
    )
    return result.stdout.strip()


def build_dotenv() -> str:
    # 개별 Secret을 읽고 하위 프로세스의 환경에 노출되지 않도록 제거한다.
    entries = {name: os.environ.pop(f"KEEPIT_ENV_{name}", "") for name in REQUIRED_ENV + OPTIONAL_ENV}
    missing = [name for name in REQUIRED_ENV if not entries[name].strip()]
    if missing:
        raise ValueError("Missing GitHub repository secrets: " + ", ".join(missing))
    if any("\x00" in value for value in entries.values()):
        raise ValueError("GitHub repository secrets cannot contain null characters")

    # Compose가 따옴표, 공백, 달러 기호를 값 그대로 읽도록 이스케이프한다.
    lines = [
        f"{name}=" + json.dumps(value, ensure_ascii=False).replace("$", "$$")
        for name, value in entries.items() if value
    ]
    dotenv = "\n".join(lines) + "\n"
    if len(dotenv.encode("utf-8")) > 4096:
        raise ValueError("The generated dotenv file exceeds the KMS limit of 4096 UTF-8 bytes")
    return dotenv


def encrypt_dotenv(region: str, dotenv: str) -> str:
    # 평문은 러너의 표준 입력으로만 AWS CLI에 전달하고, SSM에는 암호문만 보낸다.
    ciphertext = aws(
        "kms", "encrypt", "--region", region, "--key-id", DOTENV_KEY,
        "--encryption-context", DOTENV_CONTEXT,
        "--plaintext", "fileb:///dev/stdin",
        "--query", "CiphertextBlob", "--output", "text",
        input_text=dotenv,
    )
    if not re.fullmatch(r"[A-Za-z0-9+/]+={0,2}", ciphertext):
        raise RuntimeError("KMS did not return a base64 ciphertext")
    return ciphertext


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--region", required=True)
    parser.add_argument("--image", required=True)
    args = parser.parse_args()

    # 배포 명령에서 리전과 이미지 주소를 안전하게 사용할 수 있는 형태인지 검사한다.
    if not re.fullmatch(r"[a-z]{2}(?:-[a-z0-9]+)+-[0-9]+", args.region):
        parser.error("Region must be an AWS region name")
    if not re.fullmatch(
        r"[0-9]{12}\.dkr\.ecr\.[a-z0-9-]+\.amazonaws\.com/keepit-dev-app:[0-9a-f]{40}",
        args.image,
    ):
        parser.error("Image must be the ECR repository tagged with a commit SHA")

    # 빈 GitHub Secret을 주입하면 기존 .env가 손상되므로 서버 접속 전에 실패시킨다.
    try:
        dotenv = build_dotenv()
    except ValueError as error:
        parser.error(str(error))
    ciphertext = encrypt_dotenv(args.region, dotenv)

    # 현재 실행 중인 개발 EC2 한 대만 배포 대상으로 지정한다.
    instances = json.loads(
        aws(
            "ec2", "describe-instances", "--region", args.region,
            "--filters", "Name=tag:Name,Values=keepit-dev",
            "Name=instance-state-name,Values=running", "--output", "json",
        )
    )
    found = [
        instance
        for reservation in instances["Reservations"]
        for instance in reservation["Instances"]
    ]
    if len(found) != 1:
        raise RuntimeError(f"Expected one running keepit-dev instance, found {len(found)}")
    instance_ids = [found[0]["InstanceId"]]

    # MySQL 데이터 볼륨이 연결되지 않았으면 서버를 건드리기 전에 배포를 중단한다.
    volume_ids = [
        mapping["Ebs"]["VolumeId"]
        for mapping in found[0].get("BlockDeviceMappings", [])
        if mapping.get("DeviceName") == MYSQL_DEVICE_NAME and "Ebs" in mapping
    ]
    if len(volume_ids) != 1 or not re.fullmatch(r"vol-[0-9a-f]{8,17}", volume_ids[0]):
        raise RuntimeError(f"MySQL data volume is not attached at {MYSQL_DEVICE_NAME}")
    # Nitro 인스턴스는 EBS를 NVMe로 노출하므로 볼륨 ID가 들어간 고정 경로로 장치를 찾는다.
    mysql_device = "/dev/disk/by-id/nvme-Amazon_Elastic_Block_Store_" + volume_ids[0].replace("-", "")

    repo = Path(__file__).resolve().parents[2]
    compose = base64.b64encode((repo / "docker-compose.dev.yml").read_bytes()).decode()
    # MySQL 최초 초기화 때 실행할 저장소의 스크립트를 이름과 함께 전달한다.
    init_scripts = {
        # Windows 작업 트리에서 실행해도 CRLF가 셸 스크립트를 깨뜨리지 않도록 LF로 맞춘다.
        path.name: base64.b64encode(path.read_bytes().replace(b"\r\n", b"\n")).decode()
        for path in sorted((repo / "infra/mysql-initdb").glob("*.sh"))
    }
    # 저장소 스크립트는 00(가장 먼저)과 99(가장 마지막)만 쓴다. 운영자 덤프는 그 사이 번호를 쓴다.
    if not all(re.fullmatch(r"(00|99)-[a-z0-9-]+\.sh", name) for name in init_scripts):
        raise RuntimeError("Unexpected MySQL init script name")
    registry = args.image.split("/", 1)[0]
    commands = [
        "#!/bin/bash",
        "set -euo pipefail",
        # 같은 서버에서 여러 SSM 배포가 동시에 환경 파일을 교체하지 않도록 잠근다.
        "cd /opt/keepit",
        "exec 9>/run/lock/keepit-dev-deploy.lock",
        "flock -n 9",
        # MySQL 데이터 볼륨을 처음 한 번만 포맷하고, 재부팅 후에도 같은 위치에 마운트되도록 등록한다.
        f"mysql_dev='{mysql_device}'",
        f"mysql_mount='{MYSQL_MOUNT}'",
        r'''for ((attempt = 1; attempt <= 30; attempt++)); do
  [[ -b "$mysql_dev" ]] && break
  sleep 2
done
if [[ ! -b "$mysql_dev" ]]; then
  echo "MySQL data volume device was not found." >&2
  exit 1
fi
install -d -m 0755 "$mysql_mount"
if mountpoint -q "$mysql_mount"; then
  if [[ "$(readlink -f "$(findmnt -n -o SOURCE "$mysql_mount")")" != "$(readlink -f "$mysql_dev")" ]]; then
    echo "Another device is mounted at $mysql_mount." >&2
    exit 1
  fi
else
  # 배포 스크립트는 볼륨을 절대 포맷하지 않는다. blkid는 읽기 오류일 때도 "서명 없음"을 낼 수 있고,
  # 새 암호화 EBS 볼륨은 읽으면 0이 아닌 값이 나와 "새 볼륨"을 자동으로 증명할 수 없기 때문이다.
  # 운영자가 README 절차대로 한 번 포맷한 ext4(라벨 keepit-mysql)일 때만 마운트하고, 그 외에는 중단한다.
  fs_type=$(blkid -p -s TYPE -o value "$mysql_dev" 2>/dev/null || true)
  fs_label=$(blkid -p -s LABEL -o value "$mysql_dev" 2>/dev/null || true)
  if [[ "$fs_type" != ext4 || "$fs_label" != keepit-mysql ]]; then
    echo "MySQL data volume is not an ext4 file system labeled keepit-mysql (type='$fs_type', label='$fs_label')." >&2
    echo "Format it once by hand as described in infra/README.md; deployment never formats volumes." >&2
    exit 1
  fi
fi
# 재부팅 때 Docker가 MySQL 컨테이너를 복원하기 전에 볼륨이 마운트되도록 docker.service보다 먼저 마운트한다.
# nofail이라 볼륨이 없어도 부팅과 Docker는 계속되고, MySQL만 바인드 경로가 없어 시작하지 않는다.
uuid=$(blkid -s UUID -o value "$mysql_dev")
fstab_line="UUID=$uuid $mysql_mount ext4 defaults,nofail,x-systemd.before=docker.service 0 2"
if ! grep -qxF "$fstab_line" /etc/fstab; then
  sed -i "\|^UUID=$uuid |d" /etc/fstab
  echo "$fstab_line" >> /etc/fstab
  systemctl daemon-reload
fi
if ! mountpoint -q "$mysql_mount"; then
  mount "$mysql_mount"
fi
mountpoint -q "$mysql_mount"
install -d -m 0750 "$mysql_mount/data"
# MySQL 이미지는 초기 스크립트를 mysql 사용자(uid 999)로 읽으므로 적재 폴더 소유자를 맞춘다.
install -d -m 0700 -o 999 -g 999 /opt/keepit/initdb''',
        # 계정 생성·완료 표식 스크립트를 매 배포마다 저장소 버전으로 맞춘다. 실제 실행은 데이터 디렉터리가 빈 최초 1회뿐이다.
        *[
            f"printf '%s' '{script}' | base64 -d > /opt/keepit/initdb/{name}"
            for name, script in init_scripts.items()
        ],
        # entrypoint는 이름순으로 실행하므로, 운영자가 넣은 파일은 01~98로 시작하는 .sql만 허용해 완료 표식(99)이 항상 마지막에 오게 한다.
        "managed_init='" + "|".join(init_scripts) + "'",
        r'''for f in /opt/keepit/initdb/*; do
  name=${f##*/}
  [[ "|$managed_init|" == *"|$name|"* ]] && continue
  if [[ ! "$name" =~ ^(0[1-9]|[1-8][0-9]|9[0-8])-[A-Za-z0-9._-]+\.sql$ ]]; then
    echo "Unexpected MySQL init file: $name (use 01-98 prefixed .sql names only)." >&2
    exit 1
  fi
done''',
        "chmod 0600 /opt/keepit/initdb/*",
        "chown -R 999:999 /opt/keepit/initdb",
        f"printf '%s' '{compose}' | base64 -d > /opt/keepit/docker-compose.dev.yml",
        f"printf '%s\\n' 'DOCKER_IMAGE={args.image}' > /opt/keepit/.image.env",
        # EC2 역할로 복호화하고 기존 .env를 보존한 상태에서 Compose 설정을 검사한다.
        "umask 077",
        "dotenv_tmp=$(mktemp /opt/keepit/.env.XXXXXX)",
        "mysql_env_tmp=$(mktemp /opt/keepit/.mysql.env.XXXXXX)",
        "trap 'rm -f -- \"$dotenv_tmp\" \"$mysql_env_tmp\"' EXIT",
        f"aws kms decrypt --region {args.region} --key-id {DOTENV_KEY} "
        f"--encryption-context {DOTENV_CONTEXT} --cli-binary-format base64 "
        f"--ciphertext-blob '{ciphertext}' --query Plaintext --output text "
        '| base64 -d > "$dotenv_tmp"',
        'test -s "$dotenv_tmp"',
        # MySQL 컨테이너에는 앱 비밀값 전체가 아니라 DB 계정 두 항목만 이름을 바꿔 전달한다.
        "sed -n -e 's/^DB_USERNAME=/KEEPIT_DB_USERNAME=/p' -e 's/^DB_PASSWORD=/KEEPIT_DB_PASSWORD=/p' "
        '"$dotenv_tmp" > "$mysql_env_tmp"',
        'test "$(wc -l < "$mysql_env_tmp")" -eq 2',
        'if ! KEEPIT_APP_ENV_FILE="$dotenv_tmp" KEEPIT_DB_ENV_FILE="$mysql_env_tmp" '
        'docker compose --env-file .image.env '
        '-f docker-compose.dev.yml config --quiet >/dev/null 2>&1; then '
        'echo "Invalid deployment environment or Compose configuration." >&2; exit 1; fi',
        # 이미지 다운로드가 성공한 뒤에만 새 환경 파일을 활성화한다.
        f"aws ecr get-login-password --region {args.region} | docker login --username AWS --password-stdin {registry}",
        # 이전 배포가 실패해 남은 이미지 때문에 새 이미지를 받지 못하는 일이 없도록, 실행 중인 컨테이너가 쓰지 않는 이미지를 먼저 지운다.
        "docker image prune -af",
        'KEEPIT_APP_ENV_FILE="$dotenv_tmp" KEEPIT_DB_ENV_FILE="$mysql_env_tmp" '
        'docker compose --env-file .image.env -f docker-compose.dev.yml pull',
        'mv -fT -- "$dotenv_tmp" .env',
        'mv -fT -- "$mysql_env_tmp" .mysql.env',
        "docker compose --env-file .image.env -f docker-compose.dev.yml up -d --remove-orphans",
        r'''for ((attempt = 1; attempt <= 60; attempt++)); do
  if health=$(curl --fail --silent --max-time 2 --write-out '\n%{http_code}' http://127.0.0.1:8080/actuator/health) &&
     [[ "$health" == *$'\n200' ]] &&
     python3 -c 'import json, sys; sys.exit(json.load(sys.stdin).get("status") != "UP")' \
       <<< "${health%$'\n'*}" 2>/dev/null; then
    echo "Spring Boot health check passed."
    break
  fi
  if (( attempt == 60 )); then
    echo "Spring Boot did not report UP on port 8080." >&2
    docker compose --env-file .image.env -f docker-compose.dev.yml ps
    exit 1
  fi
  sleep 2
done''',
        # 새 컨테이너가 뜬 뒤에는 교체된 이전 버전 이미지까지 지워 다음 배포 공간을 확보한다.
        "docker image prune -af",
    ]
    command_id = aws(
        "ssm", "send-command", "--region", args.region,
        "--instance-ids", instance_ids[0],
        "--document-name", "AWS-RunShellScript",
        "--comment", f"Deploy {args.image.rsplit(':', 1)[1]}",
        "--parameters", json.dumps({"commands": commands}),
        "--query", "Command.CommandId", "--output", "text",
    )
    print(f"SSM command {command_id} sent to {instance_ids[0]}", flush=True)

    result = None
    for _ in range(60):
        invocation = subprocess.run([
            "aws", "ssm", "get-command-invocation", "--region", args.region,
            "--command-id", command_id, "--instance-id", instance_ids[0],
            "--output", "json",
        ], check=False, text=True, capture_output=True)
        if invocation.returncode:
            if "InvocationDoesNotExist" not in invocation.stderr:
                raise RuntimeError(invocation.stderr.strip())
        else:
            result = json.loads(invocation.stdout)
            if result["Status"] not in ("Pending", "InProgress", "Delayed"):
                break
        time.sleep(10)
    if result is None or result["Status"] in ("Pending", "InProgress", "Delayed"):
        raise RuntimeError(f"SSM deployment timed out: {command_id}")
    print(result.get("StandardOutputContent", ""))
    print(result.get("StandardErrorContent", ""))
    if result["Status"] != "Success":
        raise RuntimeError(f"SSM deployment ended with {result['Status']}")


if __name__ == "__main__":
    main()
