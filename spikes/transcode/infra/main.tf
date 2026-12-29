# Spike 6: temporary resources to measure a conversion on Fargate Spot.
# Separate from infra/main, with local state. Destroy it when the spike ends.
terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }
}

variable "aws_account_id" {
  description = "ID of the only AWS account this stack may be applied to."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.aws_account_id))
    error_message = "The AWS account ID must have exactly 12 digits."
  }
}

locals {
  region         = "us-east-1"
  name           = "youtube-clone-spike6"
  container_name = "transcode"

  # The minimum memory that Fargate accepts for each size.
  sizes = {
    "2vcpu" = { cpu = 2048, memory = 4096 }
    "4vcpu" = { cpu = 4096, memory = 8192 }
  }
}

provider "aws" {
  region = local.region

  # Refuses to run against any other account.
  allowed_account_ids = [var.aws_account_id]

  default_tags {
    tags = {
      Project = "youtube-clone"
      Stack   = "spike6"
    }
  }
}

# ---------------------------------------------------------------------------
# Resources of infra/main: only read, never changed
# ---------------------------------------------------------------------------
data "aws_vpc" "main" {
  tags = {
    Name = "youtube-clone-vpc"
  }
}

data "aws_subnets" "public" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.main.id]
  }

  tags = {
    Name = "youtube-clone-public-*"
  }
}

data "aws_ecs_cluster" "main" {
  cluster_name = "youtube-clone"
}

# ---------------------------------------------------------------------------
# Bucket: input/ has the test videos, output/ the converted ones
# ---------------------------------------------------------------------------
resource "aws_s3_bucket" "videos" {
  bucket = "${local.name}-${var.aws_account_id}"

  # "tofu destroy" also deletes the files.
  force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "videos" {
  bucket = aws_s3_bucket.videos.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "videos" {
  bucket = aws_s3_bucket.videos.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "videos" {
  bucket = aws_s3_bucket.videos.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

data "aws_iam_policy_document" "tls_only" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.videos.arn,
      "${aws_s3_bucket.videos.arn}/*",
    ]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "videos" {
  bucket = aws_s3_bucket.videos.id
  policy = data.aws_iam_policy_document.tls_only.json

  depends_on = [aws_s3_bucket_public_access_block.videos]
}

# In case the stack is forgotten.
resource "aws_s3_bucket_lifecycle_configuration" "videos" {
  bucket = aws_s3_bucket.videos.id

  rule {
    id     = "expire-everything"
    status = "Enabled"

    filter {}

    expiration {
      days = 1
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

# ---------------------------------------------------------------------------
# Image and logs
# ---------------------------------------------------------------------------
resource "aws_ecr_repository" "transcode" {
  name = local.name

  # "tofu destroy" also deletes the images.
  force_delete = true
}

resource "aws_cloudwatch_log_group" "transcode" {
  name              = "/ecs/${local.name}"
  retention_in_days = 1
}

# ---------------------------------------------------------------------------
# Network: no ingress, open egress (ECR, S3 and CloudWatch Logs)
# ---------------------------------------------------------------------------
resource "aws_security_group" "transcode" {
  name        = local.name
  description = "Spike 6 conversion task"
  vpc_id      = data.aws_vpc.main.id
}

resource "aws_vpc_security_group_egress_rule" "transcode" {
  security_group_id = aws_security_group.transcode.id
  description       = "ECR, S3 and CloudWatch Logs"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"
}

# ---------------------------------------------------------------------------
# Roles
# ---------------------------------------------------------------------------
data "aws_iam_policy_document" "ecs_tasks_trust" {
  statement {
    effect  = "Allow"
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }

    # Only for tasks of this account.
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.aws_account_id]
    }
  }
}

# Used by ECS to start the task.
resource "aws_iam_role" "execution" {
  name               = "${local.name}-execution"
  description        = "Used by ECS to start the spike 6 task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "execution" {
  # AWS does not support limiting this action to a repository.
  statement {
    sid       = "LogInToEcr"
    effect    = "Allow"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid    = "PullImage"
    effect = "Allow"
    actions = [
      "ecr:BatchGetImage",
      "ecr:GetDownloadUrlForLayer",
    ]
    resources = [aws_ecr_repository.transcode.arn]
  }

  statement {
    sid    = "WriteLogs"
    effect = "Allow"
    actions = [
      "logs:CreateLogStream",
      "logs:PutLogEvents",
    ]
    resources = ["${aws_cloudwatch_log_group.transcode.arn}:*"]
  }
}

resource "aws_iam_role_policy" "execution" {
  name   = "${local.name}-execution"
  role   = aws_iam_role.execution.id
  policy = data.aws_iam_policy_document.execution.json
}

# Used by the script.
resource "aws_iam_role" "task" {
  name               = "${local.name}-task"
  description        = "Used by the spike 6 script"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "task" {
  statement {
    sid       = "ReadInput"
    effect    = "Allow"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.videos.arn}/input/*"]
  }

  statement {
    sid       = "WriteOutput"
    effect    = "Allow"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.videos.arn}/output/*"]
  }
}

resource "aws_iam_role_policy" "task" {
  name   = "${local.name}-task"
  role   = aws_iam_role.task.id
  policy = data.aws_iam_policy_document.task.json
}

# ---------------------------------------------------------------------------
# Task: the same one in two sizes. There is no service: run.ps1 starts each task.
# ---------------------------------------------------------------------------
resource "aws_ecs_task_definition" "transcode" {
  for_each = local.sizes

  family                   = "${local.name}-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = each.value.cpu
  memory                   = each.value.memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([
    {
      name      = local.container_name
      image     = "${aws_ecr_repository.transcode.repository_url}:spike6"
      essential = true

      environment = [
        { name = "AWS_DEFAULT_REGION", value = local.region },
        { name = "BUCKET", value = aws_s3_bucket.videos.id },
      ]

      # The same as the Spot warning, and the maximum of Fargate.
      stopTimeout = 120

      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.transcode.name
          "awslogs-region"        = local.region
          "awslogs-stream-prefix" = "spike6"
        }
      }
    },
  ])
}

# ---------------------------------------------------------------------------
# Values for run.ps1 and the commands of the README
# ---------------------------------------------------------------------------
output "bucket" {
  value = aws_s3_bucket.videos.id
}

output "repository_url" {
  value = aws_ecr_repository.transcode.repository_url
}

output "cluster" {
  value = data.aws_ecs_cluster.main.cluster_name
}

output "subnet_ids" {
  value = data.aws_subnets.public.ids
}

output "security_group_id" {
  value = aws_security_group.transcode.id
}

output "log_group" {
  value = aws_cloudwatch_log_group.transcode.name
}
