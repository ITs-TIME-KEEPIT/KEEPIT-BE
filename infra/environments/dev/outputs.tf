# Terraform이 실제로 인증한 AWS 계정을 보여 줍니다.
output "deployment_account" {
  value = data.aws_caller_identity.current.account_id
}

# SSM과 ECR이 사용하는 개발 환경의 리전을 보여 줍니다.
output "deployment_region" {
  value = local.aws_region
}

# EC2 콘솔 및 SSM 명령에서 사용할 개발 서버 ID를 출력합니다.
output "ec2_instance_id" {
  value = aws_instance.app.id
}

# 개발 API에 직접 접속할 때 사용할 고정 공인 IPv4(Elastic IP)를 출력합니다.
output "ec2_public_ip" {
  description = "Elastic IP; stays the same across EC2 stop/start and instance type changes."
  value       = aws_eip.app.public_ip
}

# 운영자가 개발 EC2에 접속할 때 사용할 Session Manager 명령을 출력합니다.
output "ssm_session_command" {
  value = "aws ssm start-session --target ${aws_instance.app.id} --region ${local.aws_region} --profile keepit-dev"
}

# MySQL 데이터 볼륨 ID를 출력합니다. 스냅샷 복구와 배포 스크립트 점검에 사용합니다.
output "mysql_data_volume_id" {
  value = aws_ebs_volume.mysql_data.id
}

# 앱 컨테이너가 같은 Compose 네트워크의 MySQL 컨테이너에 접속하는 JDBC 주소입니다.
output "jdbc_url" {
  description = "Fixed in docker-compose.dev.yml; the mysql service is reachable only inside the Compose network."
  value       = "jdbc:mysql://mysql:3306/keepit?sslMode=REQUIRED&serverTimezone=Asia/Seoul&characterEncoding=UTF-8"
}

# 애플리케이션 파일 저장에 사용할 S3 버킷 이름을 출력합니다.
output "s3_bucket_name" {
  value = aws_s3_bucket.files.id
}

# Docker 이미지를 push하거나 pull할 ECR 저장소 주소를 출력합니다.
output "ecr_repository_url" {
  value = aws_ecr_repository.app.repository_url
}

# GitHub Actions가 AWS 인증 시 인수할 배포 역할의 ARN을 출력합니다.
output "github_deploy_role_arn" {
  value = aws_iam_role.github_deploy.arn
}
