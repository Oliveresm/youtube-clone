# Status queue: results of the conversions, read by the API (arch section 5).
# No queue policy: access is given only through the IAM policies of the roles.
resource "aws_sqs_queue" "status" {
  name = local.status_queue_name

  # Longer than the API takes to process a message.
  visibility_timeout_seconds = 60

  # Long polling.
  receive_wait_time_seconds = 20

  message_retention_seconds = 345600 # 4 days
  sqs_managed_sse_enabled   = true

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.status_dlq.arn
    maxReceiveCount     = 5
  })
}

# Messages that failed 5 times. Their age counts from when they were first sent,
# so this queue must keep them longer than the original one.
resource "aws_sqs_queue" "status_dlq" {
  name = "youtube-clone-status-dlq"

  message_retention_seconds = 1209600 # 14 days, the maximum
  sqs_managed_sse_enabled   = true
}
