# 개발 EC2가 사용하는 사설 네트워크를 만듭니다.
resource "aws_vpc" "main" {
  cidr_block           = "10.42.0.0/16"
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = local.name }
}

# 퍼블릭 서브넷의 인터넷 경로가 사용할 게이트웨이를 VPC에 연결합니다.
resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = local.name }
}

# 개발 EC2를 배치할 서브넷을 만듭니다. 공인 IP는 EC2 설정에서 개별 할당합니다.
resource "aws_subnet" "public" {
  vpc_id                  = aws_vpc.main.id
  cidr_block              = "10.42.0.0/24"
  availability_zone       = local.availability_zone
  map_public_ip_on_launch = false
  tags                    = { Name = "${local.name}-public" }
}

# EC2 서브넷에 연결할 라우팅 테이블을 만듭니다.
resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = "${local.name}-public" }
}

# 퍼블릭 서브넷의 기본 IPv4 경로를 인터넷 게이트웨이로 보냅니다.
resource "aws_route" "internet" {
  route_table_id         = aws_route_table.public.id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = aws_internet_gateway.main.id
}

# 기본 인터넷 경로가 들어 있는 테이블을 EC2 서브넷에 적용합니다.
resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

# Spring Boot가 실행되는 EC2에 연결할 보안 그룹을 만듭니다.
resource "aws_security_group" "app" {
  name_prefix = "${local.name}-app-"
  description = "Spring Boot ingress; administration through SSM, without SSH"
  vpc_id      = aws_vpc.main.id
}

# 허용할 IPv4 대역마다 개발 HTTP 8080 인바운드 규칙을 만듭니다.
resource "aws_vpc_security_group_ingress_rule" "http" {
  for_each = toset(["0.0.0.0/0"])

  security_group_id = aws_security_group.app.id
  cidr_ipv4         = each.value
  ip_protocol       = "tcp"
  from_port         = 8080
  to_port           = 8080
  description       = "Development Spring Boot HTTP; configure TLS before real users"
}

# 포트를 생략한 개발용 HTTP 요청이 EC2의 기본 포트에 도달하도록 허용합니다.
resource "aws_vpc_security_group_ingress_rule" "http_default_port" {
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
  description       = "Development HTTP on the default port"
}

# EC2가 SSM·ECR·S3 등에 연결할 수 있도록 IPv4 아웃바운드를 허용합니다.
resource "aws_vpc_security_group_egress_rule" "app" {
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
  description       = "Package updates, image pulls, SSM and S3"
}
