# Remote state for the main stack (arch section 7).
#
# Partial configuration: the bucket name (youtube-clone-<account-id>) is NOT
# written here so the account ID stays out of the repository (docs/setup.md).
# Run from infra/main:
#
#   tofu init -backend-config="bucket=youtube-clone-<account-id>"
terraform {
  backend "s3" {
    key          = "main/terraform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}
