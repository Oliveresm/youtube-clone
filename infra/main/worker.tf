# Worker: converts the videos of the jobs queue (arch section 5.2,
# docs/worker-contract.md sections 3 and 7). It has no service: the dispatcher
# starts each task. Its names are in dispatcher.tf, which has permissions on them.

# ---------------------------------------------------------------------------
# Image repository, separate from the one of the API
# ---------------------------------------------------------------------------
resource "aws_ecr_repository" "worker" {
  name = local.worker_name

  # A tag always means the same image, so going back to an old tag is reliable.
  image_tag_mutability = "IMMUTABLE"

  # "tofu destroy" must work without manual steps.
  force_delete = true
}

# Old images are billed by size.
resource "aws_ecr_lifecycle_policy" "worker" {
  repository = aws_ecr_repository.worker.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Expire untagged images after 1 day"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep only the last 3 images"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = 3
        }
        action = { type = "expire" }
      },
    ]
  })
}

# ---------------------------------------------------------------------------
# Network: no ingress, open egress
# ---------------------------------------------------------------------------
resource "aws_security_group" "worker" {
  name        = local.worker_name
  description = "Video worker on ECS"
  vpc_id      = aws_vpc.main.id

  tags = {
    Name = local.worker_name
  }
}

resource "aws_vpc_security_group_egress_rule" "worker_to_internet" {
  security_group_id = aws_security_group.worker.id
  description       = "ECR, S3, SQS and CloudWatch Logs"
  ip_protocol       = "-1"
  cidr_ipv4         = "0.0.0.0/0"

  tags = {
    Name = "${local.worker_name}-to-internet"
  }
}

# ---------------------------------------------------------------------------
# Execution role: ECS uses it to start the task. The worker cannot.
# ---------------------------------------------------------------------------
resource "aws_iam_role" "worker_execution" {
  name               = local.worker_execution_role_name
  description        = "Used by ECS to start the worker task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "worker_execution" {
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
    resources = [aws_ecr_repository.worker.arn]
  }

  # The wildcard covers the streams of this group.
  statement {
    sid    = "WriteLogs"
    effect = "Allow"
    actions = [
      "logs:CreateLogStream",
      "logs:PutLogEvents",
    ]
    resources = ["${aws_cloudwatch_log_group.worker.arn}:*"]
  }
}

resource "aws_iam_role_policy" "worker_execution" {
  name   = local.worker_execution_role_name
  role   = aws_iam_role.worker_execution.id
  policy = data.aws_iam_policy_document.worker_execution.json
}

# ---------------------------------------------------------------------------
# Task role: used by the worker, which opens files uploaded by strangers.
# ---------------------------------------------------------------------------
resource "aws_iam_role" "worker_task" {
  name               = local.worker_task_role_name
  description        = "Used by the video worker"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "worker_task" {
  statement {
    sid       = "ReadUploads"
    effect    = "Allow"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.raw_videos.arn}/raw/*"]
  }

  statement {
    sid    = "ReadAndWriteConvertedFiles"
    effect = "Allow"
    actions = [
      "s3:GetObject",
      "s3:PutObject",
    ]
    resources = ["${aws_s3_bucket.processed_videos.arn}/videos/*"]
  }

  # Makes S3 answer 404 instead of 403 when a video is not converted yet. A
  # condition on the prefix would break that.
  statement {
    sid       = "ListConvertedFiles"
    effect    = "Allow"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.processed_videos.arn]
  }

  statement {
    sid    = "TakeJobs"
    effect = "Allow"
    actions = [
      "sqs:ChangeMessageVisibility",
      "sqs:DeleteMessage",
      "sqs:ReceiveMessage",
    ]
    resources = ["arn:aws:sqs:${var.aws_region}:${var.aws_account_id}:${local.jobs_queue_name}"]
  }

  statement {
    sid       = "ReportResults"
    effect    = "Allow"
    actions   = ["sqs:SendMessage"]
    resources = [aws_sqs_queue.status.arn]
  }
}

resource "aws_iam_role_policy" "worker_task" {
  name   = local.worker_task_role_name
  role   = aws_iam_role.worker_task.id
  policy = data.aws_iam_policy_document.worker_task.json
}

# ---------------------------------------------------------------------------
# Task
# ---------------------------------------------------------------------------
resource "aws_cloudwatch_log_group" "worker" {
  name              = "/ecs/${local.worker_name}"
  retention_in_days = 7
}

resource "aws_ecs_task_definition" "worker" {
  family                   = local.worker_name
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 4096
  memory                   = 8192
  execution_role_arn       = aws_iam_role.worker_execution.arn
  task_role_arn            = aws_iam_role.worker_task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([
    {
      name      = "worker"
      image     = "${aws_ecr_repository.worker.repository_url}:${var.worker_image_tag}"
      essential = true
      user      = "10001:10001"

      environment = [
        { name = "AWS_DEFAULT_REGION", value = var.aws_region },
        { name = "JOBS_QUEUE_URL", value = local.jobs_queue_url },
        { name = "PROCESSED_BUCKET", value = local.processed_bucket_name },
        { name = "RAW_BUCKET", value = local.raw_bucket_name },
        { name = "STATUS_QUEUE_URL", value = local.status_queue_url },
      ]

      # AWS returns the empty "add". Without it, every plan would replace the task.
      linuxParameters = {
        capabilities = {
          add  = []
          drop = ["ALL"]
        }
      }

      # The same as the Spot warning, and the maximum of Fargate.
      stopTimeout = 120

      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.worker.name
          "awslogs-region"        = var.aws_region
          "awslogs-stream-prefix" = "worker"
        }
      }
    },
  ])
}
