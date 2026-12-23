# Remote state for the bootstrap stack (arch section 7, task T1.5).
#
# Partial configuration: the bucket name (youtube-clone-<account-id>) is NOT
# written here so the account ID stays out of the repository.
#
# One-time migration of the existing local state (run by the user, from infra/bootstrap):
#
#   tofu init -migrate-state -backend-config="bucket=youtube-clone-<account-id>"
#
# Answer "yes" when asked to copy the local state to the new backend.
# Later inits use the same command without -migrate-state (or add -reconfigure).
terraform {
  backend "s3" {
    key          = "bootstrap/terraform.tfstate"
    region       = "us-east-1"
    encrypt      = true
    use_lockfile = true
  }
}
