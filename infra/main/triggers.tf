# Triggers of the dispatcher Lambda (arch section 5.2 step 1): each new upload, and a
# check every 5 minutes that retries what could not be started.
#
# Nothing can call the function without the two permissions below, so they are created
# last, once the worker and the alarms exist. On destroy, the triggers go first.

# ---------------------------------------------------------------------------
# New uploads
# ---------------------------------------------------------------------------
# The ARN of a bucket has no account ID, so the account is checked too: a deleted
# bucket name can be taken by someone else.
resource "aws_lambda_permission" "raw_bucket" {
  statement_id   = "AllowRawBucket"
  function_name  = aws_lambda_function.dispatcher.function_name
  action         = "lambda:InvokeFunction"
  principal      = "s3.amazonaws.com"
  source_arn     = aws_s3_bucket.raw_videos.arn
  source_account = var.aws_account_id

  depends_on = [
    aws_cloudwatch_metric_alarm.jobs_age,
    aws_cloudwatch_metric_alarm.jobs_dlq,
    aws_cloudwatch_metric_alarm.status_dlq,
    aws_ecs_cluster_capacity_providers.main,
    aws_ecs_task_definition.worker,
    aws_iam_role_policy.worker_execution,
    aws_iam_role_policy.worker_task,
    aws_lambda_function_event_invoke_config.dispatcher,
    aws_vpc_security_group_egress_rule.worker_to_internet,
  ]
}

# Only signed uploads. The claims of the dispatcher are in the same bucket, but under
# another prefix and written with PUT, so they cannot start it again.
resource "aws_s3_bucket_notification" "raw_videos" {
  bucket = aws_s3_bucket.raw_videos.id

  lambda_function {
    id                  = "dispatch-upload"
    lambda_function_arn = aws_lambda_function.dispatcher.arn
    events              = ["s3:ObjectCreated:Post"]
    filter_prefix       = "raw/"
    filter_suffix       = ".mp4"
  }

  # S3 checks the permission when it saves the notification.
  depends_on = [aws_lambda_permission.raw_bucket]
}

# ---------------------------------------------------------------------------
# Every 5 minutes
# ---------------------------------------------------------------------------
# Without "state" on purpose: the rule is paused and resumed outside OpenTofu
# (docs/setup.md), and a plan must not show it. Editing this rule can resume it.
resource "aws_cloudwatch_event_rule" "dispatcher" {
  name                = "youtube-clone-dispatcher-schedule"
  description         = "Starts a worker if there are videos waiting"
  schedule_expression = "rate(5 minutes)"
}

# The ARN of the rule already includes the account.
resource "aws_lambda_permission" "schedule" {
  statement_id  = "AllowSchedule"
  function_name = aws_lambda_function.dispatcher.function_name
  action        = "lambda:InvokeFunction"
  principal     = "events.amazonaws.com"
  source_arn    = aws_cloudwatch_event_rule.dispatcher.arn

  depends_on = [
    aws_cloudwatch_metric_alarm.jobs_age,
    aws_cloudwatch_metric_alarm.jobs_dlq,
    aws_cloudwatch_metric_alarm.status_dlq,
    aws_ecs_cluster_capacity_providers.main,
    aws_ecs_task_definition.worker,
    aws_iam_role_policy.worker_execution,
    aws_iam_role_policy.worker_task,
    aws_lambda_function_event_invoke_config.dispatcher,
    aws_vpc_security_group_egress_rule.worker_to_internet,
  ]
}

# A rule without a target does nothing, so this is what switches the schedule on.
resource "aws_cloudwatch_event_target" "dispatcher" {
  rule = aws_cloudwatch_event_rule.dispatcher.name
  arn  = aws_lambda_function.dispatcher.arn

  depends_on = [aws_lambda_permission.schedule]
}
