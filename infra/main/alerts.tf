# Email alerts for the admin (arch section 5.3).
# No KMS encryption: CloudWatch cannot publish to a topic that uses the default
# SNS key, and the messages carry no secrets.
resource "aws_sns_topic" "alerts" {
  name = "youtube-clone-alerts"
}

# Receives nothing until the link of the confirmation email is opened. AWS
# deletes it if that does not happen within 48 hours (docs/setup.md).
resource "aws_sns_topic_subscription" "alerts_email" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

# RDS CPU credits that are being billed, which have no spending cap (arch section 3).
resource "aws_cloudwatch_metric_alarm" "database_surplus_credits" {
  alarm_name        = "youtube-clone-rds-surplus-credits"
  alarm_description = "ALARM: RDS is billing extra CPU credits, with no cap. Check what keeps the database busy, or stop the API and then the database. OK: no extra credits are being billed now."

  namespace   = "AWS/RDS"
  metric_name = "CPUSurplusCreditsCharged"
  dimensions  = { DBInstanceIdentifier = aws_db_instance.main.identifier }

  # RDS publishes CPU credit metrics only every 5 minutes.
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0

  # The database is often stopped, and then it publishes nothing.
  treat_missing_data = "notBreaching"

  alarm_actions = [aws_sns_topic.alerts.arn]
  ok_actions    = [aws_sns_topic.alerts.arn]
}

# Messages that used up their attempts (arch section 5.2 step 4). One email when the
# first one arrives: until the DLQ is empty again, new ones send no other.
resource "aws_cloudwatch_metric_alarm" "jobs_dlq" {
  alarm_name        = "youtube-clone-jobs-dlq"
  alarm_description = "A video failed 3 times and is no longer being converted. Find the cause in the logs of the worker, then send it back to its queue within 7 days of the upload. Steps: docs/setup.md, 'When an alert arrives'. No other email arrives until this DLQ is empty."

  namespace   = "AWS/SQS"
  metric_name = "ApproximateNumberOfMessagesVisible"
  dimensions  = { QueueName = aws_sqs_queue.jobs_dlq.name }

  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0

  # SQS publishes nothing about a queue that nobody uses.
  treat_missing_data = "notBreaching"

  alarm_actions = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "status_dlq" {
  alarm_name        = "youtube-clone-status-dlq"
  alarm_description = "The API failed 5 times to process the result of a video, so its state is not up to date. Find the cause in the logs of the API, then send the message back to its queue. Steps: docs/setup.md, 'When an alert arrives'. No other email arrives until this DLQ is empty."

  namespace   = "AWS/SQS"
  metric_name = "ApproximateNumberOfMessagesVisible"
  dimensions  = { QueueName = aws_sqs_queue.status_dlq.name }

  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 0

  treat_missing_data = "notBreaching"

  alarm_actions = [aws_sns_topic.alerts.arn]
}

# The only warning of a worker that cannot start, or that dies before it reads the
# queue. The triggers of the dispatcher must not exist without it.
resource "aws_cloudwatch_metric_alarm" "jobs_age" {
  alarm_name        = "youtube-clone-jobs-age"
  alarm_description = "A video has been waiting or converting for more than 2 hours. If a worker is running, it may only be a long queue. If none is, look at the logs of the dispatcher. The job is deleted 24 hours after the upload. Steps: docs/setup.md, 'When an alert arrives'."

  namespace   = "AWS/SQS"
  metric_name = "ApproximateAgeOfOldestMessage"
  dimensions  = { QueueName = aws_sqs_queue.jobs.name }

  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 7200 # 2 hours

  # An empty queue has no oldest message.
  treat_missing_data = "notBreaching"

  alarm_actions = [aws_sns_topic.alerts.arn]
}
