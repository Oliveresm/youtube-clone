variable "aws_region" {
  description = "AWS region for the main stack."
  type        = string
  default     = "us-east-1"
}

variable "aws_account_id" {
  description = "ID of the only AWS account this stack may be applied to."
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.aws_account_id))
    error_message = "The AWS account ID must have exactly 12 digits."
  }
}
