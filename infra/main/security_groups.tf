# Traffic path: VPC Link -> API (8080) -> database (5432), arch section 3.
# Rules are separate resources because the VPC Link and API groups reference
# each other. The worker security group belongs to the worker (task T5.2).
locals {
  api_port      = 8080
  database_port = 5432
}

# ---------------------------------------------------------------------------
# API Gateway VPC Link: no ingress; egress only to the API.
# ---------------------------------------------------------------------------
resource "aws_security_group" "vpc_link" {
  name        = "youtube-clone-vpc-link"
  description = "API Gateway VPC Link"
  vpc_id      = aws_vpc.main.id

  tags = {
    Name = "youtube-clone-vpc-link"
  }
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_api" {
  security_group_id            = aws_security_group.vpc_link.id
  description                  = "API port"
  ip_protocol                  = "tcp"
  from_port                    = local.api_port
  to_port                      = local.api_port
  referenced_security_group_id = aws_security_group.api.id

  tags = {
    Name = "youtube-clone-vpc-link-to-api"
  }
}

# ---------------------------------------------------------------------------
# API service: ingress only from the VPC Link; open egress.
# ---------------------------------------------------------------------------
resource "aws_security_group" "api" {
  name        = "youtube-clone-api"
  description = "API service on ECS"
  vpc_id      = aws_vpc.main.id

  tags = {
    Name = "youtube-clone-api"
  }
}

resource "aws_vpc_security_group_ingress_rule" "api_from_vpc_link" {
  security_group_id            = aws_security_group.api.id
  description                  = "API port from the VPC Link"
  ip_protocol                  = "tcp"
  from_port                    = local.api_port
  to_port                      = local.api_port
  referenced_security_group_id = aws_security_group.vpc_link.id

  tags = {
    Name = "youtube-clone-api-from-vpc-link"
  }
}

resource "aws_vpc_security_group_egress_rule" "api_to_internet" {
  security_group_id = aws_security_group.api.id
  description       = "ECR, Google JWKS, SQS, SSM and the database"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"

  tags = {
    Name = "youtube-clone-api-to-internet"
  }
}

# ---------------------------------------------------------------------------
# Database: ingress only from the API; no egress.
# ---------------------------------------------------------------------------
resource "aws_security_group" "database" {
  name        = "youtube-clone-database"
  description = "RDS PostgreSQL"
  vpc_id      = aws_vpc.main.id

  tags = {
    Name = "youtube-clone-database"
  }
}

resource "aws_vpc_security_group_ingress_rule" "database_from_api" {
  security_group_id            = aws_security_group.database.id
  description                  = "PostgreSQL from the API"
  ip_protocol                  = "tcp"
  from_port                    = local.database_port
  to_port                      = local.database_port
  referenced_security_group_id = aws_security_group.api.id

  tags = {
    Name = "youtube-clone-database-from-api"
  }
}
