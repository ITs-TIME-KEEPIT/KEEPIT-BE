# MySQL 컨테이너 데이터 전용 EBS 볼륨을 EC2와 같은 가용 영역에 만듭니다.
# 루트 디스크는 EC2 교체 시 삭제되므로 DB 파일은 이 볼륨에만 저장합니다.
resource "aws_ebs_volume" "mysql_data" {
  availability_zone = local.availability_zone
  size              = 10
  type              = "gp3"
  encrypted         = true

  # 아래 DLM 정책이 이 태그로 일일 스냅샷 대상을 찾습니다.
  tags = {
    Name     = "${local.name}-mysql-data"
    Snapshot = "${local.name}-mysql"
  }

  # Terraform이 실수로 DB 볼륨을 삭제하거나 교체하는 것을 막습니다.
  lifecycle {
    prevent_destroy = true
  }
}

# 데이터 볼륨을 개발 EC2에 연결합니다. 포맷·마운트는 배포 스크립트가 처음 한 번 수행합니다.
resource "aws_volume_attachment" "mysql_data" {
  device_name = "/dev/sdf"
  volume_id   = aws_ebs_volume.mysql_data.id
  instance_id = aws_instance.app.id

  # 분리 전에 EC2를 중지해 MySQL이 쓰는 중인 파일 시스템을 강제로 떼어 내지 않게 합니다.
  stop_instance_before_detaching = true
}

# DLM이 EBS 스냅샷을 만들고 지울 때 인수할 서비스 역할의 신뢰 정책입니다.
data "aws_iam_policy_document" "dlm_trust" {
  # 허용할 동작은 STS를 통한 역할 인수입니다.
  statement {
    actions = ["sts:AssumeRole"]

    # 역할을 인수할 AWS 서비스 주체를 DLM으로 제한합니다.
    principals {
      type        = "Service"
      identifiers = ["dlm.amazonaws.com"]
    }
  }
}

# RDS 자동 백업을 대신할 스냅샷 작업용 역할을 만듭니다.
resource "aws_iam_role" "dlm" {
  name               = "${local.name}-dlm"
  assume_role_policy = data.aws_iam_policy_document.dlm_trust.json
}

# AWS 관리형 DLM 서비스 정책으로 스냅샷 생성·삭제 권한을 부여합니다.
resource "aws_iam_role_policy_attachment" "dlm" {
  role       = aws_iam_role.dlm.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AWSDataLifecycleManagerServiceRole"
}

# 매일 한국시간 오전 3시에 DB 볼륨 스냅샷을 만들고 최근 7개만 보관합니다.
# 실행 중 스냅샷은 crash-consistent이며 InnoDB 복구에 의존하므로, 중요한 변경 전에는 mysqldump도 함께 받습니다.
resource "aws_dlm_lifecycle_policy" "mysql_data" {
  description        = "Daily snapshots of the keepit-dev MySQL data volume"
  execution_role_arn = aws_iam_role.dlm.arn
  state              = "ENABLED"

  # 태그가 일치하는 EBS 볼륨을 스냅샷 대상으로 지정합니다.
  policy_details {
    resource_types = ["VOLUME"]
    target_tags    = { Snapshot = "${local.name}-mysql" }

    # 스냅샷 시각은 UTC 기준이며 18:00 UTC는 한국시간 03:00입니다.
    schedule {
      name      = "daily"
      copy_tags = true

      # 24시간마다 지정한 시각에 스냅샷을 만듭니다.
      create_rule {
        interval      = 24
        interval_unit = "HOURS"
        times         = ["18:00"]
      }

      # 오래된 스냅샷은 개수 기준으로 자동 삭제합니다.
      retain_rule {
        count = 7
      }
    }
  }

  depends_on = [aws_iam_role_policy_attachment.dlm]
}
