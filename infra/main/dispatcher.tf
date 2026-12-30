# Dispatcher Lambda: accepts uploads and starts the worker (arch section 5.2,
# docs/worker-contract.md sections 2 and 7). Nothing invokes it until T5.4.
locals {
  dispatcher_name = "youtube-clone-dispatcher"

  # Names of resources that later tasks create: T5.2 (worker) and T5.3 (queue).
  # They must use these locals, because the permissions below already do.
  worker_name                = "youtube-clone-worker"
  worker_execution_role_name = "youtube-clone-worker-execution"
  worker_task_role_name      = "youtube-clone-worker-task"
  jobs_queue_name            = "youtube-clone-jobs"

  jobs_queue_url = "https://sqs.${var.aws_region}.amazonaws.com/${var.aws_account_id}/${local.jobs_queue_name}"
}

# ---------------------------------------------------------------------------
# Role
# ---------------------------------------------------------------------------
data "aws_iam_policy_document" "dispatcher_trust" {
  statement {
    effect  = "Allow"
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "dispatcher" {
  name               = local.dispatcher_name
  description        = "Used by the dispatcher Lambda"
  assume_role_policy = data.aws_iam_policy_document.dispatcher_trust.json
}

data "aws_iam_policy_document" "dispatcher" {
  statement {
    sid     = "ReadUploadsAndClaims"
    effect  = "Allow"
    actions = ["s3:GetObject"]
    resources = [
      "${aws_s3_bucket.raw_videos.arn}/claims/*",
      "${aws_s3_bucket.raw_videos.arn}/raw/*",
    ]
  }

  # Never under raw/, whose events start this function.
  statement {
    sid       = "ClaimVideos"
    effect    = "Allow"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.raw_videos.arn}/claims/*"]
  }

  statement {
    sid     = "SendMessages"
    effect  = "Allow"
    actions = ["sqs:SendMessage"]
    resources = [
      "arn:aws:sqs:${var.aws_region}:${var.aws_account_id}:${local.jobs_queue_name}",
      aws_sqs_queue.status.arn,
    ]
  }

  statement {
    sid       = "CountJobs"
    effect    = "Allow"
    actions   = ["sqs:GetQueueAttributes"]
    resources = ["arn:aws:sqs:${var.aws_region}:${var.aws_account_id}:${local.jobs_queue_name}"]
  }

  # Limited by its condition: this action has no resource for a whole family.
  statement {
    sid       = "FindWorker"
    effect    = "Allow"
    actions   = ["ecs:ListTasks"]
    resources = ["*"]

    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  statement {
    sid       = "StartWorker"
    effect    = "Allow"
    actions   = ["ecs:RunTask"]
    resources = ["arn:aws:ecs:${var.aws_region}:${var.aws_account_id}:task-definition/${local.worker_name}:*"]

    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  # Only the two roles of the worker, and only to give them to an ECS task.
  statement {
    sid     = "PassWorkerRoles"
    effect  = "Allow"
    actions = ["iam:PassRole"]
    resources = [
      "arn:aws:iam::${var.aws_account_id}:role/${local.worker_execution_role_name}",
      "arn:aws:iam::${var.aws_account_id}:role/${local.worker_task_role_name}",
    ]

    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }

  # The wildcard covers the streams of this group.
  statement {
    sid    = "WriteLogs"
    effect = "Allow"
    actions = [
      "logs:CreateLogStream",
      "logs:PutLogEvents",
    ]
    resources = ["${aws_cloudwatch_log_group.dispatcher.arn}:*"]
  }

  # Lambda uses it to report the invocations that failed.
  statement {
    sid       = "ReportFailures"
    effect    = "Allow"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.alerts.arn]
  }
}

resource "aws_iam_role_policy" "dispatcher" {
  name   = local.dispatcher_name
  role   = aws_iam_role.dispatcher.id
  policy = data.aws_iam_policy_document.dispatcher.json
}

# ---------------------------------------------------------------------------
# Function
# ---------------------------------------------------------------------------
resource "aws_cloudwatch_log_group" "dispatcher" {
  name              = "/aws/lambda/${local.dispatcher_name}"
  retention_in_days = 7
}

# No dependencies to package: the runtime includes boto3.
data "archive_file" "dispatcher" {
  type             = "zip"
  source_file      = "${path.module}/../../lambda/dispatcher.py"
  output_path      = "${path.module}/build/dispatcher.zip"
  output_file_mode = "0644"
}

resource "aws_lambda_function" "dispatcher" {
  function_name = local.dispatcher_name
  description   = "Queues each accepted upload and starts the worker"
  role          = aws_iam_role.dispatcher.arn

  filename         = data.archive_file.dispatcher.output_path
  source_code_hash = data.archive_file.dispatcher.output_base64sha256
  handler          = "dispatcher.handler"
  runtime          = "python3.13"
  architectures    = ["arm64"]
  memory_size      = 256
  timeout          = 60

  # One run at a time is what keeps a single worker. Free, and not the same as
  # provisioned concurrency. Other events wait up to 6 hours, they are not lost.
  reserved_concurrent_executions = 1

  # T5.2 adds WORKER_SECURITY_GROUP_ID. Without it, the function fails before
  # calling AWS.
  environment {
    variables = {
      ECS_CLUSTER        = aws_ecs_cluster.main.name
      JOBS_QUEUE_URL     = local.jobs_queue_url
      STATUS_QUEUE_URL   = local.status_queue_url
      WORKER_SUBNET_IDS  = join(",", [for subnet in aws_subnet.public : subnet.id])
      WORKER_TASK_FAMILY = local.worker_name
    }
  }

  # The log group must exist first, or Lambda would create one that never expires.
  depends_on = [
    aws_cloudwatch_log_group.dispatcher,
    aws_iam_role_policy.dispatcher,
  ]
}

# An event that fails 3 times is sent to the admin by email. It does not cover a
# worker that cannot be started: the alarm on the age of the jobs queue does (T5.3).
resource "aws_lambda_function_event_invoke_config" "dispatcher" {
  function_name                = aws_lambda_function.dispatcher.function_name
  maximum_retry_attempts       = 2
  maximum_event_age_in_seconds = 21600 # 6 hours

  destination_config {
    on_failure {
      destination = aws_sns_topic.alerts.arn
    }
  }
}
