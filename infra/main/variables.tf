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

variable "firebase_project_id" {
  description = "Firebase project ID: issuer and audience of the tokens the API accepts."
  type        = string

  # Same rule as AuthProperties in the backend.
  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]$", var.firebase_project_id))
    error_message = "It is not a valid Firebase project ID."
  }
}

variable "admin_firebase_uids" {
  description = "Firebase UIDs of the admins, separated by commas without spaces. Use \"none\" to have no admin."
  type        = string
  sensitive   = true

  # SSM rejects empty values.
  validation {
    condition     = can(regex("^[A-Za-z0-9_-]+(,[A-Za-z0-9_-]+)*$", var.admin_firebase_uids))
    error_message = "It must be a list of UIDs separated by commas without spaces, or \"none\"."
  }
}

variable "alert_email" {
  description = "Email address that receives the alerts. Its subscription must be confirmed from the email."
  type        = string

  validation {
    condition     = can(regex("^[^@\\s<>,]+@[^@\\s<>,]+\\.[^@\\s<>,.]+$", var.alert_email))
    error_message = "It must be one valid email address, such as name@example.com."
  }
}

variable "api_image_tag" {
  description = "Tag of the API image in ECR, such as the short commit hash. Changing it deploys that image."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$", var.api_image_tag)) && var.api_image_tag != "latest"
    error_message = "It must be a valid image tag other than \"latest\", because tags are immutable."
  }
}

variable "worker_image_tag" {
  description = "Tag of the worker image in ECR, such as the short commit hash. The next conversions use that image."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$", var.worker_image_tag)) && var.worker_image_tag != "latest"
    error_message = "It must be a valid image tag other than \"latest\", because tags are immutable."
  }
}
