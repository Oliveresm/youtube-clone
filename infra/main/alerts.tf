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
