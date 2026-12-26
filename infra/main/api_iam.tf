# Roles of the API task (arch section 8). Their names must start with
# "youtube-clone-": the CI role can only manage those (arch section 7).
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

# ---------------------------------------------------------------------------
# Execution role: ECS uses it to start the task. The application cannot.
# ---------------------------------------------------------------------------
resource "aws_iam_role" "api_execution" {
  name               = "youtube-clone-api-execution"
  description        = "Used by ECS to start the API task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "api_execution" {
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
    resources = [aws_ecr_repository.backend.arn]
  }

  # The wildcard covers the streams of this group: ECS creates one per task,
  # named after the ID of the task.
  statement {
    sid    = "WriteLogs"
    effect = "Allow"
    actions = [
      "logs:CreateLogStream",
      "logs:PutLogEvents",
    ]
    resources = ["${aws_cloudwatch_log_group.api.arn}:*"]
  }

  # The password uses the default SSM key, which needs no kms:Decrypt here.
  statement {
    sid     = "ReadParameters"
    effect  = "Allow"
    actions = ["ssm:GetParameters"]
    resources = [
      aws_ssm_parameter.admin_firebase_uids.arn,
      aws_ssm_parameter.database_password.arn,
    ]
  }
}

resource "aws_iam_role_policy" "api_execution" {
  name   = "youtube-clone-api-execution"
  role   = aws_iam_role.api_execution.id
  policy = data.aws_iam_policy_document.api_execution.json
}

# ---------------------------------------------------------------------------
# Task role: used by the application.
# ---------------------------------------------------------------------------
resource "aws_iam_role" "api_task" {
  name               = "youtube-clone-api-task"
  description        = "Used by the API application"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "api_task" {
  # The presigned POST is valid only if its signer has this permission.
  statement {
    sid       = "SignUploads"
    effect    = "Allow"
    actions   = ["s3:PutObject"]
    resources = ["arn:aws:s3:::${local.raw_bucket_name}/raw/*"]
  }

  # Files of a deleted or rejected video.
  statement {
    sid       = "ListConvertedFiles"
    effect    = "Allow"
    actions   = ["s3:ListBucket"]
    resources = ["arn:aws:s3:::${local.processed_bucket_name}"]
  }

  statement {
    sid       = "DeleteConvertedFiles"
    effect    = "Allow"
    actions   = ["s3:DeleteObject"]
    resources = ["arn:aws:s3:::${local.processed_bucket_name}/videos/*"]
  }

  statement {
    sid    = "ReadStatusQueue"
    effect = "Allow"
    actions = [
      "sqs:DeleteMessage",
      "sqs:GetQueueAttributes",
      "sqs:ReceiveMessage",
    ]
    resources = ["arn:aws:sqs:${var.aws_region}:${var.aws_account_id}:${local.status_queue_name}"]
  }
}

resource "aws_iam_role_policy" "api_task" {
  name   = "youtube-clone-api-task"
  role   = aws_iam_role.api_task.id
  policy = data.aws_iam_policy_document.api_task.json
}
