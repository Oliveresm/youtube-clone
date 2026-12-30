# Jobs queue: videos to convert, one message each, read by the worker (arch section
# 5.2, docs/worker-contract.md sections 3 and 7). Its name is in dispatcher.tf.
# No queue policy in any queue: access is given only through the IAM policies of
# the roles.
resource "aws_sqs_queue" "jobs" {
  name = local.jobs_queue_name

  # The worker renews it every minute, and gives the job up after 4 without success.
  visibility_timeout_seconds = 300

  # Long polling.
  receive_wait_time_seconds = 20

  # A message that expires is deleted: it does not go to the DLQ.
  message_retention_seconds = 86400 # 1 day
  sqs_managed_sse_enabled   = true

  # With more than 3, the alarm on the age of this queue would miss the last
  # attempts: its metric ignores messages received 3 times or more.
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.jobs_dlq.arn
    maxReceiveCount     = 3
  })
}

# Videos that failed 3 times. The uploaded file expires after 7 days, before these
# messages do.
resource "aws_sqs_queue" "jobs_dlq" {
  name = "youtube-clone-jobs-dlq"

  message_retention_seconds = 1209600 # 14 days, the maximum
  sqs_managed_sse_enabled   = true
}

# Status queue: results of the conversions, read by the API (arch section 5).
resource "aws_sqs_queue" "status" {
  name = local.status_queue_name

  # Longer than the API takes to process a message.
  visibility_timeout_seconds = 60

  # Long polling.
  receive_wait_time_seconds = 20

  # The API can be switched off for days, and the results wait here.
  message_retention_seconds = 1209600 # 14 days, the maximum
  sqs_managed_sse_enabled   = true

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.status_dlq.arn
    maxReceiveCount     = 5
  })
}

# Messages that failed 5 times. Their age counts from when they were first sent, so
# the time they waited in the original queue is subtracted from these 14 days.
resource "aws_sqs_queue" "status_dlq" {
  name = "youtube-clone-status-dlq"

  message_retention_seconds = 1209600 # 14 days, the maximum
  sqs_managed_sse_enabled   = true
}
