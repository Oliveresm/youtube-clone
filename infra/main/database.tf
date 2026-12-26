# RDS PostgreSQL and its generated password (arch sections 3 and 7).
locals {
  database_name     = "youtube_clone"
  database_username = "youtube_clone"

  # Increase by one to rotate the password, then restart the API task.
  database_password_version = 1
}

# ---------------------------------------------------------------------------
# Password. Ephemeral values and write-only (_wo) arguments are never written
# to the state or the plan, so its only copy outside RDS is the SSM parameter.
# ---------------------------------------------------------------------------
# Different on every run, but stored only when the version above changes.
ephemeral "random_password" "database" {
  length = 32

  # RDS rejects some special characters.
  special = false
}

resource "aws_ssm_parameter" "database_password" {
  name        = "/youtube-clone/db-password"
  description = "Password of the RDS database user"
  type        = "SecureString"
  tier        = "Standard"

  value_wo         = ephemeral.random_password.database.result
  value_wo_version = local.database_password_version
}

# RDS takes the password from SSM, not from the generator: if an apply stops
# between the two, the next one still gives RDS the stored password.
ephemeral "aws_ssm_parameter" "database_password" {
  arn = aws_ssm_parameter.database_password.arn
}

# ---------------------------------------------------------------------------
# Instance
# ---------------------------------------------------------------------------
resource "aws_db_subnet_group" "main" {
  name        = "youtube-clone"
  description = "RDS PostgreSQL"
  subnet_ids  = [for subnet in aws_subnet.public : subnet.id]
}

resource "aws_db_instance" "main" {
  identifier     = "youtube-clone"
  engine         = "postgres"
  engine_version = "17"
  instance_class = "db.t4g.micro"
  multi_az       = false

  # Minor versions only; AWS applies them in the maintenance window.
  auto_minor_version_upgrade = true

  # Encrypted with the AWS managed key (aws/rds).
  allocated_storage = 20
  storage_type      = "gp3"
  storage_encrypted = true

  db_name             = local.database_name
  username            = local.database_username
  password_wo         = ephemeral.aws_ssm_parameter.database_password.value
  password_wo_version = local.database_password_version

  db_subnet_group_name   = aws_db_subnet_group.main.name
  vpc_security_group_ids = [aws_security_group.database.id]
  port                   = local.database_port
  publicly_accessible    = false

  # No hidden costs: no storage autoscaling, Enhanced Monitoring, Performance
  # Insights, log exports or Extended Support (enabled by default in the API).
  max_allocated_storage           = 0
  monitoring_interval             = 0
  performance_insights_enabled    = false
  enabled_cloudwatch_logs_exports = []
  engine_lifecycle_support        = "open-source-rds-extended-support-disabled"

  # The AWS Free plan rejects longer retentions when the instance is created.
  backup_retention_period = 1

  # "tofu destroy" must work without manual steps and leave nothing billed.
  # Destroying or replacing this instance deletes all its data and backups.
  delete_automated_backups = true
  deletion_protection      = false
  skip_final_snapshot      = true
}
