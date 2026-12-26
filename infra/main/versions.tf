terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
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
