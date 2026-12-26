# Remote state for the bootstrap stack (arch section 7, task T1.5).
#
# Partial configuration: the bucket name (youtube-clone-<account-id>) is NOT
# written here so the account ID stays out of the repository.
#
# The bucket must exist first (docs/setup.md). Run from infra/bootstrap:
#
#   tofu init -backend-config="bucket=youtube-clone-<account-id>"
terraform {
  backend "s3" {
    key          = "bootstrap/terraform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}
