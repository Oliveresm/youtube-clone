terraform {
  # 1.11 introduced ephemeral values, which keep the RDS password out of the state.
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
    # Creates the zip of the dispatcher Lambda.
    archive = {
      source  = "hashicorp/archive"
      version = "~> 2.7"
    }
    # Generates the RDS password. 3.7 introduced its ephemeral version.
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}

provider "aws" {
  region = var.aws_region

  # Refuses to run against any other account.
  allowed_account_ids = [var.aws_account_id]

  default_tags {
    tags = {
      Project = "youtube-clone"
      Stack   = "main"
    }
  }
}
