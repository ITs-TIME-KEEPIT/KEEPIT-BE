# KEEPIT 최소 사양 AWS 설계 · 검토안

이 코드는 **개발·실습용 EC2 1대(Spring Boot + MySQL 컨테이너) + MySQL 데이터 EBS 1개 + S3 1개 + ECR 1개**를 관리합니다.
2026-11-28에 RDS를 제거하고 EC2 안의 MySQL 컨테이너로 DB를 옮기도록 코드를 바꿨습니다. 이미 RDS가 있는 계정은 아래 [RDS → MySQL 컨테이너 전환 절차](#rds--mysql-컨테이너-전환-절차)를 따릅니다.
2026-11-19에 서울 리전 개발 환경에 Terraform 계획을 적용했습니다. 리소스 37개를 생성했으며 EC2의 SSM 연결, RDS 사용 가능 상태, 자동 백업 1일 보관을 확인했습니다.

## 검토할 구성

| 항목 | 개발 환경 설정 | 선택 이유 |
| --- | --- | --- |
| 계정 / 리전 | `781953768324` / 서울 `ap-northeast-2` | 로그인 프로필과 일치, 한국 사용자 접속 고려 |
| EC2 | `t3.small`, 2 vCPU / RAM 2 GiB, Ubuntu 24.04 x86_64 | JVM(최대 heap 512 MiB)과 MySQL(buffer pool 256 MiB)을 한 대에서 함께 실행 |
| EC2 디스크 | 암호화 gp3 20 GiB, swap 1 GiB 포함 | 8 GiB에서 배포 이미지를 받다 디스크 부족으로 실패해 증설(#29) |
| DB | `mysql:8.4` 컨테이너(`docker-compose.dev.yml`), 호스트 포트 미공개 | RDS 고정비 제거. 앱은 Compose 내부 네트워크로만 접속 |
| DB 디스크 | 별도 암호화 gp3 10 GiB(`/dev/sdf` → `/srv/keepit/mysql-volume`), `prevent_destroy` | EC2 교체·루트 디스크 삭제와 무관하게 DB 파일 보존 |
| DB 백업 | DLM 일일 스냅샷 03:00 KST, 7개 보관 | RDS 자동 백업 대체. crash-consistent이므로 중요한 변경 전에는 `mysqldump` 병행 |
| S3 | Standard, 사용량 과금, 비공개, SSE-S3 | 파일 저장, 예약 용량 없음 |
| 네트워크 | VPC 1개, EC2 퍼블릭 서브넷 1개 | DB가 EC2 안에 있어 격리 서브넷·DB 보안 그룹 불필요 |
| 서버 관리 | Session Manager, SSH 포트·키 없음 | 인바운드 관리 포트 불필요 |
| DB 비밀번호 | GitHub Secret `DB_USERNAME`·`DB_PASSWORD`를 배포 시 KMS로 암호화해 전달, root는 무작위 | 비밀번호를 코드·user data·Terraform state에 넣지 않음 |
| 공인 IP | Elastic IP 1개를 EC2에 연결, `prevent_destroy` | 중지·시작·사양 변경 후에도 주소 유지. 요금은 자동 할당 공인 IPv4와 같음 |
| 고정비 부가 서비스 | NAT Gateway·ALB·유료 VPC endpoint 미생성 | 개발 환경 고정비 최소화 |

`t3.micro`(1 GiB)는 JVM과 MySQL을 함께 실행하면 OOM 위험이 커서 `t3.small`을 사용합니다.
ARM 이미지를 별도 빌드·검증하면 `t4g.small`을 비교할 수 있지만, 현재 설계의 AMI는 x86 전용입니다.
20 GiB 디스크에도 많은 이미지·빌드 캐시를 보관하지 않습니다. 빌드는 GitHub Actions에서 수행하고, 배포 스크립트가 이미지를 받기 전과 배포 후에 실행 중이 아닌 이미지를 정리합니다.

```mermaid
flowchart LR
    User[개발 사용자] -->|HTTP 80 또는 8080 · 개발용| App
    Operator[운영자] -->|SSM · 외부 SSH 차단| App
    subgraph EC2[EC2 t3.small]
        App[Spring Boot 컨테이너] -->|MySQL 3306 · TLS\nCompose 내부 네트워크| DB[MySQL 8.4 컨테이너]
    end
    DB --> EBS[(암호화 EBS gp3 10 GiB\nDLM 일일 스냅샷)]
    App -->|HTTPS · Instance Role| S3[Private S3 Standard]
```

`network.tf`에서 개발 EC2의 **80번과 8080번**을 전체 IPv4(`0.0.0.0/0`)에 허용합니다. Compose는 두 포트를 Spring Boot의 8080으로 연결합니다. 22번과 MySQL 3306은 외부에 열지 않습니다(호스트 포트로도 공개하지 않음).
비공개 실습이면 두 HTTP 인바운드 규칙을 제외하고, 본인만 접속하려면 두 규칙의 접근 범위를 본인 공인 IPv4의 `/32` 대역으로 수정합니다.
아직 도메인·인증서를 정하지 않아 443은 열지 않습니다. 실제 사용자 로그인·개인정보를 처리하기 전 HTTPS 구성이 별도로 필요합니다.

## 비용과 변경 계획

- [항목별 예상 비용](review/cost-estimate.md): 월 730시간, S3 1GB·스냅샷 5GB 가정 **$25.64/월**(이전 RDS 구성 $36.26), 세금·크레딧 차감 전
- [기존 인프라 plan 검토 결과](review/plan-summary.md): ECR·배포 권한 추가 전 **31개 생성, 변경 0개, 삭제 0개**
- [공개 단가 원본](review/pricing-seoul.json): AWS Price List API의 서울 리전 응답

ECR 이미지 저장량·요청과 배포 관련 사용량은 위 기존 인프라 예상 비용에 포함되지 않았습니다.
크레딧의 실제 잔액·만료·적용 조건은 확인하지 않았으므로 무료라고 보장하지 않습니다.
전송·요청·EBS 스냅샷 등 사용량 비용은 예상 기본 합계 밖에서 발생할 수 있습니다.
EC2는 `standard` 모드로 추가 CPU credit 과금 대신 성능 제한을 선택했습니다.
AWS Budgets와 Free Tier 알림 설정을 권장합니다. 알림은 비용 상한이나 자동 종료 기능이 아닙니다.

## 코드 구성

```text
infra/
  environments/dev/
    versions.tf              # Terraform/AWS Provider 및 초기 local backend
    providers.tf             # 계정·리전, 공식 Ubuntu AMI, 공통 태그
    network.tf               # 웹 접근 범위, VPC, 서브넷, 라우팅, Security Group
    compute.tf               # EC2 사양, Instance Profile, S3 권한, SSM
    database.tf              # MySQL 데이터 EBS 볼륨·연결, DLM 일일 스냅샷
    storage.tf               # S3 접근 차단·암호화·버전 보관
    outputs.tf               # IP, 데이터 볼륨 ID, JDBC URL 등 비밀값 없는 출력
    templates/bootstrap.sh   # Docker/Compose·SSM·swap·로그 제한
    .terraform.lock.hcl      # 검증한 Provider 버전과 체크섬; Git에 포함
  mysql-initdb/               # MySQL 최초 초기화 스크립트: 00 앱 계정 생성, 99 완료 표식
  scripts/
    review_plan.py           # 저장된 plan의 보안·비용 경계 검사
    estimate_cost.py         # 공개 단가 스냅샷에서 비용 재계산
  review/                    # 사용자 검토 문서
```

## 로컬에서 검토하기

AWS CLI와 Terraform을 설치한 뒤 새 PowerShell에서 `infra/environments/dev`로 이동합니다. `aws sts get-caller-identity --profile keepit-dev`로 계정이 `781953768324`인지 확인합니다. 세션이 만료됐다면 `aws login --profile keepit-dev`로 인증을 갱신합니다.

같은 PowerShell에서 로그인 세션의 임시 자격 증명을 환경변수로 설정합니다. Terraform이 이 터미널에서 실행될 때 세 환경변수를 물려받습니다.

```powershell
$keepitCredentials = aws configure export-credentials --profile keepit-dev --format process | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or -not $keepitCredentials.SessionToken) {
    throw 'keepit-dev 임시 자격 증명을 가져오지 못했습니다.'
}

$env:AWS_ACCESS_KEY_ID = $keepitCredentials.AccessKeyId
$env:AWS_SECRET_ACCESS_KEY = $keepitCredentials.SecretAccessKey
$env:AWS_SESSION_TOKEN = $keepitCredentials.SessionToken
Remove-Variable keepitCredentials
```

같은 터미널에서 처음 실행할 때는 `terraform init -lockfile=readonly`로 초기화합니다. 아래 명령으로 계획을 생성하고 확인합니다.

```powershell
terraform plan -out=review.tfplan
terraform show -no-color review.tfplan
```

생성 전용·네트워크·암호화·비용 경계를 검토하려면 아래 명령을 실행합니다.

```powershell
terraform show -json review.tfplan | python ../../scripts/review_plan.py
python ../../scripts/estimate_cost.py
```

개발 환경 값은 해당 `.tf` 파일에서 변경합니다. 계정·리전은 `providers.tf`, EC2 사양은 `compute.tf`, 80·8080 접근 대역은 `network.tf`, DB 볼륨·스냅샷은 `database.tf`, MySQL 버전·메모리 설정은 저장소 루트의 `docker-compose.dev.yml`에서 지정합니다.

`review_plan.py`는 서울·t3.small·RDS 제거 구성을 검사하는 검토 도구입니다. 삭제는 RDS 관련 리소스만 허용합니다.
리전·사양·인바운드 정책 변경 시 코드와 요금, 검증 조건 및 검토 문서를 함께 갱신해야 합니다.
`.terraform/`, `*.tfstate*`, `*.tfplan`, 실제 `*.tfvars`는 Git에서 제외합니다.
계정 ID는 비밀키가 아니며 Provider의 `allowed_account_ids`가 다른 계정으로의 실수 적용을 차단합니다.
임시 자격 증명은 현재 PowerShell과 그 하위 프로세스에서 사용합니다. 작업을 마치면 PowerShell을 닫습니다.

## 승인 후 진행 순서

1. 리전·비용·사양·공개 HTTP 접근·백업 보관 정책을 검토받습니다.
2. 최신 데이터로 plan을 다시 만들고 리소스 생성 권한·Free Tier 제한·크레딧 잔액·리전 할당량을 확인합니다.
3. 검토한 저장 계획을 수동으로 적용합니다.
4. EC2의 `/opt/keepit/bootstrap-complete`와 `/var/log/cloud-init-output.log`, SSM Online 상태를 확인합니다.
5. 앱 이미지 빌드·DB 계정·운영 비밀값·HTTPS·S3 접근 방식을 연결하는 배포 작업을 별도로 검토합니다.

plan 성공은 EC2·EBS·DLM API의 모든 IAM 권한·실제 부팅·패키지 설치 성공을 보장하지 않습니다.
실행 계정에는 필요한 EC2·EBS·DLM·S3·IAM 작업 및 `iam:PassRole` 등의 권한이 있어야 합니다. 이 검토 작업은 사용자 IAM 권한을 변경하지 않았습니다.

## 애플리케이션 연결 시 필요한 작업

PR이 `develop`에 병합되어 push 이벤트가 발생하면 `.github/workflows/cd.yml`이 빌드·테스트 후 ECR에 커밋 SHA 이미지로 push하고 SSM으로 개발 EC2에서 `docker-compose.dev.yml`을 실행합니다. 자동·수동 배포 모두 `develop`에서 실행하며, AWS 배포 역할도 해당 브랜치의 OIDC 토큰만 허용합니다. `docker-compose.yml`은 로컬 PC의 MySQL·선택적 Redis 용도입니다. `docker-compose.prod.yml`은 Nginx를 포함한 향후 운영용 파일이며 현재 자동 배포 대상이 아닙니다.

| 환경 | Compose | Spring 프로필 | DB | 외부 포트 | 현재 배포 트리거 |
| --- | --- | --- | --- | --- | --- |
| 로컬 PC | `docker-compose.yml` | `local` (IDE/bootRun) | 로컬 MySQL 컨테이너 | 앱 8080은 IDE에서 실행 | 개발자가 직접 실행 |
| 개발 EC2 | `docker-compose.dev.yml` | `dev` | 같은 EC2의 MySQL 컨테이너(데이터는 별도 EBS), GitHub Secret에서 생성한 `/opt/keepit/.env` | 호스트 80·8080 → 앱 8080 | `develop` push 또는 `develop`에서 수동 실행 |
| 향후 운영 | `docker-compose.prod.yml` | `prod` | 운영 전용 DB·비밀값 필요 | Nginx 80 | 아직 없음 |

운영 배포는 개발 배포의 설정을 바꾸는 방식이 아니라 별도 인프라·환경변수·권한·워크플로를 마련해야 합니다. 운영 배포 트리거는 현재 정의되지 않았습니다. 예를 들어 릴리스 태그를 만들 때 운영 전용 GitHub Actions 작업을 실행하도록 나중에 설정할 수 있습니다.
첫 배포 전 Terraform으로 개발 배포 KMS 키·IAM 정책·MySQL 데이터 볼륨을 적용합니다. GitHub 저장소의 **Settings → Secrets and variables → Actions → Repository secrets**에 아래 항목을 각각 등록합니다. Secret 이름에는 표의 이름을, 값에는 `KEY=` 접두어 없이 실제 앱 설정값을 입력합니다. 기존 EC2를 전환할 때는 DB 비밀번호와 JWT 서명 키를 유지합니다.

| Repository Secret 이름 | 필수 | 등록할 값 |
| --- | --- | --- |
| `DB_USERNAME` | 예 | 앱 DB 계정 이름(`root` 불가). MySQL 컨테이너가 최초 초기화 때 이 계정을 만듭니다 |
| `DB_PASSWORD` | 예 | 해당 앱 계정의 비밀번호 |
| `JWT_SECRET` | 예 | 기존 개발 JWT 서명 키 |
| `AWS_REGION` | 예 | `ap-northeast-2` |
| `AWS_S3_BUCKET` | 예 | Terraform `s3_bucket_name` 출력 |
| `KAKAO_APP_ID` | 선택 | 다른 카카오 앱을 쓸 때 해당 숫자 ID. 기본값은 `1659627` |
| `KAKAO_ADMIN_KEY` | 예 | 회원 탈퇴 시 카카오 연결을 끊는 앱 어드민 키. 서버에서만 사용하며 클라이언트에 노출하지 않습니다. |
| `FIREBASE_SERVICE_ACCOUNT` | 예 | FCM 푸시용 Firebase 서비스 계정 키 JSON 파일의 **내용 전체**(Firebase 콘솔 → 프로젝트 설정 → 서비스 계정에서 받은 파일을 그대로 붙여 넣기). 비어 있으면 배포가 서버 접속 전에 실패하므로 이 변경을 배포하기 전에 등록합니다. 키 파일은 저장소·메신저에 올리지 않습니다. |

`DB_URL`은 `docker-compose.dev.yml`에서 `jdbc:mysql://mysql:3306/keepit?...`으로 고정하므로 더 이상 Secret으로 받지 않습니다. 기존 `DB_URL` Secret은 지워도 됩니다.
`DB_USERNAME`·`DB_PASSWORD`는 MySQL 데이터 디렉터리가 비어 있는 **최초 초기화 때만** 계정 생성에 쓰입니다. 초기화가 끝난 뒤 Secret만 바꾸면 MySQL 계정은 바뀌지 않으므로, MySQL에서 먼저 바꾼 뒤 Secret을 갱신하고 배포합니다.
- 비밀번호 변경: `ALTER USER '<계정>'@'%' IDENTIFIED BY '<새 비밀번호>';`
- 계정 이름 변경: `RENAME USER '<기존 계정>'@'%' TO '<새 계정>'@'%';` (권한은 그대로 따라갑니다). 새 계정을 따로 만들 때는 `CREATE USER` 후 `GRANT ALL ON keepit.* TO ...`로 권한을 줍니다.
- 공식 이미지의 `MYSQL_USER`·`MYSQL_PASSWORD`는 비밀번호를 SQL에 이스케이프 없이 넣어 `'`·`\`가 든 값이 깨지므로 쓰지 않습니다. `infra/mysql-initdb/00-keepit-app-user.sh`가 값을 이스케이프해 계정을 만듭니다.

배포 러너가 개별 Secret을 Compose dotenv 형식으로 합쳐 KMS로 암호화한 뒤 암호문을 SSM에 전달합니다. 생성한 파일은 UTF-8 4,096바이트까지 지원합니다. EC2가 자기 IAM 역할로 복호화해 권한 `0600`의 `/opt/keepit/.env`로 저장하고, 그중 DB 계정 두 항목만 `KEEPIT_DB_USERNAME`·`KEEPIT_DB_PASSWORD`로 바꿔 `/opt/keepit/.mysql.env`에 저장합니다. 배포 스크립트는 같은 단계에서 데이터 볼륨을 마운트하고(포맷은 하지 않음, 아래 전환 절차 2-1단계에서 한 번 수동으로 포맷), 재부팅 때 Docker보다 먼저 마운트되도록 `/etc/fstab`에 `x-systemd.before=docker.service`로 등록합니다. 또 `infra/mysql-initdb/`의 초기화 스크립트를 `/opt/keepit/initdb`로 복사합니다. EC2를 교체해도 워크플로가 파일을 다시 생성합니다. 값을 변경한 뒤 `develop`의 워크플로를 수동으로 실행하면 컨테이너에 반영됩니다.

수동 실행은 GitHub의 **Actions → Deploy to EC2 → Run workflow**에서 `develop`을 선택합니다. GitHub가 수동 실행을 제공하려면 기본 브랜치에도 해당 워크플로 파일이 있어야 합니다.

- Compose 파일과 암호화된 개발 환경 파일은 배포 워크플로가 SSM으로 전달
- MySQL root 비밀번호는 최초 초기화 때 무작위로 생성. 앱은 `DB_USERNAME` 계정만 사용
- 앱 DB 비밀번호와 JWT 서명 키는 GitHub Secret으로 관리. Terraform은 KMS 키와 IAM 권한만 관리
- EC2 Role은 해당 S3 버킷 접근, ECR 이미지 pull, SSM 기본 권한과 개발 환경 파일의 KMS 복호화 권한을 보유.
- 앱 → MySQL 연결은 `sslMode=REQUIRED`로, MySQL이 자동 생성한 인증서를 사용해 암호화. 같은 EC2의 Docker 내부 네트워크이며, 운영 환경에서는 별도 DB와 인증서 검증을 설계
- 개발 프로필의 S3 서비스는 비공개 파일에 10분 유효한 서명 다운로드 URL을 생성합니다.
- 파일 CORS는 프런트엔드 도메인이 결정된 후 필요한 origin·method만 허용
- JVM heap은 `docker-compose.dev.yml`의 `JAVA_TOOL_OPTIONS=-Xms128m -Xmx512m`, MySQL은 buffer pool 256 MiB·performance_schema 끔. 실사용 메모리를 보고 조정
- SSM 브라우저 콘솔로 서버 관리 가능. 로컬 `aws ssm start-session` 사용 시 Session Manager plugin도 별도 필요
- S3 서버 접근 로그·CloudTrail data events·요청 메트릭, SSM 세션 로그를 운영 전 검토 권장. 추가 저장·이벤트·메트릭 요금이 있어 최소 구성에는 미생성

## RDS → MySQL 컨테이너 전환 절차

이미 RDS가 적용된 계정을 전환할 때만 필요합니다. RDS 데이터를 버려도 되면 3단계를 건너뜁니다.
`develop`에 이 변경이 병합되면 CD가 바로 새 Compose로 배포하므로 **1~3단계를 병합 전에 끝냅니다.** 데이터 볼륨이 연결되지 않았으면 배포 스크립트는 서버를 바꾸기 전에 실패합니다.

1. 기존 RDS 주소를 적어 둡니다. 이 변경 후에는 `rds_endpoint` 출력이 사라집니다.

   ```powershell
   aws rds describe-db-instances --db-instance-identifier keepit-dev --query "DBInstances[0].Endpoint.Address" --output text --region ap-northeast-2 --profile keepit-dev
   ```

2. RDS는 그대로 둔 채 EC2 사양 변경과 데이터 볼륨·스냅샷만 먼저 적용합니다. `t3.micro → t3.small` 변경으로 EC2가 **중지·시작되고 공인 IPv4가 바뀝니다.**

   ```powershell
   terraform plan -out=phase1.tfplan -target="aws_instance.app" -target="aws_volume_attachment.mysql_data" -target="aws_dlm_lifecycle_policy.mysql_data"
   terraform apply phase1.tfplan
   ```

2-1. **데이터 볼륨을 한 번만 직접 포맷합니다.** 배포 스크립트는 기존 데이터를 지울 위험 때문에 볼륨을 절대 포맷하지 않고, ext4·라벨 `keepit-mysql`이 아니면 배포를 중단합니다. 새 암호화 EBS 볼륨은 읽으면 0이 아닌 값이 나오므로 내용으로 "새 볼륨"을 판단할 수 없어, 사람이 볼륨 ID와 상태를 확인하고 포맷합니다. Session Manager로 EC2에 접속해 실행합니다.

   ```bash
   vol=<terraform output -raw mysql_data_volume_id 값>   # 예: vol-045956ad73f53f546
   dev=/dev/disk/by-id/nvme-Amazon_Elastic_Block_Store_${vol//-/}
   lsblk -o NAME,SIZE,FSTYPE,LABEL,MOUNTPOINT "$(readlink -f "$dev")"   # 10G, FSTYPE·MOUNTPOINT 비어 있어야 함
   sudo blkid -p "$dev"; echo "blkid_rc=$?"                                 # 출력 없이 2여야 함
   sudo mkfs.ext4 -L keepit-mysql "$dev"                                     # 기존 파일 시스템이 있으면 확인을 묻고 멈춤
   ```

   이미 `keepit-mysql` 라벨의 ext4로 포맷된 볼륨은 다시 포맷하지 않습니다. EC2를 교체하거나 스냅샷에서 볼륨을 복구할 때도 포맷 없이 그대로 연결합니다.

3. Session Manager로 EC2에 접속해 RDS 덤프를 초기 적재 폴더에 만듭니다. MySQL 컨테이너는 데이터 디렉터리가 비어 있는 최초 실행 때 이름순으로 `00` 앱 계정 생성 → `10-keepit.sql` 덤프 적재 → `99` 완료 표식 기록을 실행합니다. 표식이 있어야 healthy가 되고, 앱은 그 후 시작합니다.

   ```bash
   sudo install -d -m 0750 /opt/keepit/initdb
   sudo docker run --rm -it -v /opt/keepit/initdb:/dump mysql:8.4 \
     sh -c 'mysqldump -h <1단계 주소> -u <DB_USERNAME> -p --single-transaction --no-tablespaces --set-gtid-purged=OFF keepit > /dump/10-keepit.sql'
   sudo chmod 0600 /opt/keepit/initdb/10-keepit.sql
   sudo chmod 0700 /opt/keepit/initdb
   sudo chown -R 999:999 /opt/keepit/initdb
   ```

   `/opt/keepit/initdb`에 직접 넣는 파일은 **`01`~`98`로 시작하는 `.sql`만** 허용합니다(예: `10-keepit.sql`). 완료 표식 스크립트(`99-`)가 항상 마지막에 실행되도록, 배포 스크립트가 다른 이름을 발견하면 배포를 중단합니다.

   MySQL 이미지는 초기 SQL을 root가 아니라 `mysql` 사용자(uid 999)로 읽습니다. 소유자를 바꾸지 않으면 컨테이너가 `Permission denied`로 종료됩니다. 배포 스크립트도 매 배포 때 이 폴더의 소유자를 맞춥니다.

   **초기화가 중간에 실패하면** 데이터 디렉터리에 시스템 테이블은 남지만 완료 표식은 없습니다. 공식 이미지는 다음 시작 때 초기화를 건너뛰므로, MySQL은 떠도 healthcheck가 계속 실패하고 앱은 시작하지 않습니다. 원인을 고친 뒤 아래처럼 데이터 디렉터리를 비우고 다시 배포합니다. **완료 표식이 있는 정상 DB에는 실행하지 않습니다.**

   먼저 실패 원인을 로그로 확인합니다. 그다음 아래 스크립트를 **root 권한으로 한 번에** 실행합니다. 컨테이너 정지 실패, 볼륨 미마운트, MySQL 데이터 디렉터리가 아님, 완료 표식 있음, 표식 확인 중 오류 중 하나라도 해당하면 아무것도 지우지 않고 멈춥니다. 표식은 `find`로 **없다는 것이 확인된 경우에만** 삭제로 넘어갑니다.

   ```bash
   sudo docker logs keepit-mysql 2>&1 | grep -E 'ERROR|Entrypoint'
   sudo bash -euo pipefail -c '
     cd /opt/keepit
     docker compose --env-file .image.env -f docker-compose.dev.yml stop app mysql
     [ "$(docker inspect -f "{{.State.Running}}" keepit-mysql)" = false ] || { echo "MySQL이 아직 실행 중: 중단" >&2; exit 1; }
     mount=/srv/keepit/mysql-volume
     data="$mount/data"
     mountpoint -q "$mount" || { echo "볼륨이 마운트되지 않음: 중단" >&2; exit 1; }
     [ -d "$data/mysql" ] || { echo "MySQL 데이터 디렉터리가 아님: 중단" >&2; exit 1; }
     marker=$(find "$data" -maxdepth 1 -name .keepit-init-complete -print -quit)
     [ -z "$marker" ] || { echo "완료 표식 있음(정상 DB): 중단" >&2; exit 1; }
     find "$data" -mindepth 1 -delete
     echo "데이터 디렉터리를 비웠습니다. 배포를 다시 실행하세요."
   '
   ```

4. 변경을 `develop`에 병합해 배포합니다. 배포 로그에서 health check 통과와 데이터 이관을 확인한 뒤 `sudo rm /opt/keepit/initdb/10-keepit.sql`로 덤프를 지웁니다.
   이어서 EC2를 한 번 재부팅해 볼륨이 Docker보다 먼저 마운트되는지 확인합니다. 재부팅 후 아래 결과에서 마운트 시각이 Docker 시작보다 앞서고, `keepit-mysql`·`keepit-app`이 모두 실행 중이며 health가 `UP`이어야 합니다.

   ```bash
   sudo reboot
   # 다시 접속한 뒤
   systemctl show -p Id -p ActiveEnterTimestamp "$(systemd-escape --path --suffix=mount /srv/keepit/mysql-volume)" docker.service
   sudo docker ps --format '{{.Names}} {{.Status}}'
   curl -s http://127.0.0.1:8080/actuator/health
   ```
5. RDS 삭제 방지를 끄고 나머지 변경(RDS·DB 서브넷·DB 보안 그룹 삭제)을 적용합니다. state에 남은 설정대로 최종 스냅샷 `keepit-dev-final`이 만들어집니다.

   ```powershell
   aws rds modify-db-instance --db-instance-identifier keepit-dev --no-deletion-protection --apply-immediately --region ap-northeast-2 --profile keepit-dev
   terraform plan -out=review.tfplan
   terraform show -json review.tfplan | python ../../scripts/review_plan.py
   terraform apply review.tfplan
   ```

6. GitHub의 `DB_URL` Secret을 지우고, 이관이 확인되면 RDS 최종 스냅샷을 삭제해 보관 요금을 멈춥니다.

## 데이터 보관·정리와 state

- MySQL 데이터 볼륨은 DLM이 매일 한국시간 오전 3:00에 스냅샷을 만들고 최근 7개를 보관합니다. 단일 EC2·단일 AZ 구성이라 EC2 장애 시 스냅샷으로 복구합니다.
- S3 버전 관리 활성화. 이전 버전은 7일 후 만료, 미완료 multipart 업로드는 1일 후 정리합니다. 현재 버전은 자동 만료하지 않습니다.
- MySQL 데이터 볼륨과 S3는 `prevent_destroy`가 켜져 있어 일반적인 destroy가 중단됩니다.
- 정리할 때 별도 승인을 받고 백업을 확보한 후 이 보호 장치를 의도적으로 해제해야 합니다. `force_destroy`는 켜지 않습니다.
- 기존 RDS 삭제 시 최종 스냅샷 `keepit-dev-final`이 남습니다. 이관을 확인하고 직접 지우기 전까지 과금됩니다.
- 개발 서버 주소는 Elastic IP(`ec2_public_ip` 출력)로 고정합니다. EC2를 교체해도 `aws_eip_association`이 같은 주소를 다시 연결합니다. Elastic IP는 `prevent_destroy`로 보호하며, 반납하면 같은 주소를 되찾을 수 없습니다.
- `aws_instance.app`의 `associate_public_ip_address`는 바꾸면 EC2가 교체되므로 `true`로 둡니다. Elastic IP를 연결하면 자동 할당 주소는 AWS가 회수합니다.
- EC2 root disk는 종료 시 삭제됩니다. DB 파일은 별도 EBS 볼륨, 사용자 파일은 S3에 보관합니다. Compose는 볼륨 안의 `data` 디렉터리가 없으면 MySQL을 시작하지 않아, 마운트 실패 시 루트 디스크에 빈 DB를 만들지 않습니다. 배포 중 GitHub Secret으로 `.env`를 다시 만들고 ECR에서 이미지를 다운로드합니다.
- 현재는 단독 검토용 local state입니다. 첫 apply 후 state를 잃으면 리소스 연결을 잃으므로 Git 외부의 암호화된 저장소에 백업해야 합니다.
- **팀이 apply하기 전에는 S3 backend(버전 관리·암호화·퍼블릭 차단·`use_lockfile=true`)로 이전해야 합니다.**
  state 전용 버킷은 애플리케이션 파일 버킷과 분리하고 선행 생성한 뒤 backend 변경과 `terraform init -migrate-state`를 진행합니다.
  이번 최소안에는 state 전용 버킷과 그 bootstrap apply를 포함하지 않았습니다.
- 환경을 분리하려면 dev 디렉터리를 다른 계정/환경 전용 root module과 state로 분리하고 이름·태그·CIDR을 함께 변경합니다.

## 공식 참고

- [Terraform AWS Provider](https://registry.terraform.io/providers/hashicorp/aws/latest/docs)
- [MySQL Docker 공식 이미지](https://hub.docker.com/_/mysql)
- [Amazon Data Lifecycle Manager](https://docs.aws.amazon.com/ebs/latest/userguide/snapshot-lifecycle.html)
- [Nitro 인스턴스의 NVMe EBS 장치](https://docs.aws.amazon.com/ebs/latest/userguide/nvme-ebs-volumes.html)
- [S3 보안 권장 사항](https://docs.aws.amazon.com/AmazonS3/latest/userguide/security-best-practices.html)
- [Ubuntu SSM Agent](https://docs.aws.amazon.com/systems-manager/latest/userguide/agent-install-ubuntu.html)
- [Terraform S3 state backend](https://developer.hashicorp.com/terraform/language/backend/s3)
