variable "aws_region" {
  description = "AWS region for the bootstrap stack."
  type        = string
  default     = "us-east-1"
}

variable "budget_email" {
  description = "Email address subscribed to the AWS Budget notifications."
  type        = string

  validation {
    condition     = can(regex("^[^@\\s<>,]+@[^@\\s<>,]+\\.[^@\\s<>,.]+$", var.budget_email))
    error_message = "It must be one valid email address, such as name@example.com."
  }
}

# The GitHub repository that the CI roles trust (arch section 7). No defaults: a
# default would make another person's account trust the wrong repository.
variable "github_owner" {
  description = "GitHub user or organization that owns the repository, with its exact upper and lower case."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9][A-Za-z0-9_-]*$", var.github_owner))
    error_message = "It must be the GitHub user or organization name only, without @ or /."
  }
}

variable "github_owner_id" {
  description = "Numeric ID of the GitHub owner."
  type        = string

  validation {
    condition     = can(regex("^[0-9]+$", var.github_owner_id))
    error_message = "The GitHub owner ID must contain only digits."
  }
}

variable "github_repo" {
  description = "GitHub repository name, without the owner, with its exact upper and lower case."
  type        = string

  validation {
    condition     = can(regex("^[A-Za-z0-9._-]+$", var.github_repo))
    error_message = "It must be the repository name only, without the owner."
  }
}

variable "github_repo_id" {
  description = "Numeric ID of the GitHub repository."
  type        = string

  validation {
    condition     = can(regex("^[0-9]+$", var.github_repo_id))
    error_message = "The GitHub repository ID must contain only digits."
  }
}
