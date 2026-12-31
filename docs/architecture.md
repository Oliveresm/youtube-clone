# Cloud Infrastructure Architecture (Revision 4)

This document is the single source of truth for **how** the system is built on AWS. `docs/requirements.md` says **what** the system must do; when both touch the same topic, this document wins.

## 1. Architectural Overview & Rationale
This is a **Cost-Optimized Cloud-Native Architecture** (~$25-$30 USD/month), not strictly serverless: it runs one 24/7 container and one relational database. It uses Public Subnets with strict Security Groups (SGs) to avoid ~$35/month NAT Gateway charges, and compensates with tight IAM, lifecycle policies and cost controls.

Not used, to keep the fixed cost down: NAT Gateway, load balancers (ALB), Secrets Manager and customer-managed KMS keys (encryption uses SSE-S3 and the default SSM key).

## 2. IaC Stacks
Everything runs in the region `us-east-1`. Two independent OpenTofu stacks:

* **`bootstrap` stack (applied once, never destroyed with the app):**
  * S3 state bucket: versioning on, Block Public Access on, SSE-S3 encryption, and a bucket policy that denies non-TLS requests. Access is controlled through IAM only: do **not** add principal-based `Deny` statements (they can lock the admin out). The `infra` role receives its permissions on this bucket in its own IAM policy.
  * GitHub OIDC identity provider.
  * The two CI IAM roles (see section 7).
  * **AWS Budget** of $30 with email notifications at 80% and 100% (actual) plus a forecast alert, using the Budget's native email subscribers (no SNS topic needed). It lives here so cost protection is active before anything else is created and survives every destroy of the app.
* **`main` stack:** everything else (VPC, ECS, RDS, S3 app buckets, CloudFront, pipeline, alerts). This is the stack that `tofu destroy` removes.

## 3. Network & Compute Layer
* **VPC & Subnets:**
  * Custom VPC with **public subnets only**, spanning **2 AZs** (required by the RDS subnet group and useful for future growth).
  * VPC `10.0.0.0/16`; subnets `10.0.1.0/24` in `us-east-1a` and `10.0.2.0/24` in `us-east-1b`. Subnets do not auto-assign public IPv4 addresses; the ECS tasks request theirs.
  * Internet Gateway; no NAT Gateway.
* **Compute (ECS Fargate Spot only):**
  * Capacity provider: `FARGATE_SPOT` only. The API service runs one task; the worker is a separate task (section 5.2). The provider must be associated with the cluster (`aws_ecs_cluster_capacity_providers`) and the service must reference it in its `capacity_provider_strategy`.
  * Task size: **0.5 vCPU / 1 GB RAM** (Spring Boot needs the 1 GB). CPU architecture of the API task and its image: **`X86_64`**.
  * Public IPv4 auto-assigned (~$3.60/month per IP, only while the task runs).
  * **Accepted trade-off:** a Spot interruption or lack of Spot capacity causes minutes of downtime. SQS buffers events meanwhile, so no state updates are lost.
  * *Security:* ECS SG denies all ingress except from the API Gateway VPC Link SG on the app port. Outbound open (ECR, Google JWKS, SQS, SSM).
  * *Deploys:* `deployment_minimum_healthy_percent = 0`, `deployment_maximum_percent = 100`, and Availability Zone rebalancing off. ECS stops the old task before it starts the new one, so two tasks are never paid at once. **Accepted trade-off:** every deploy causes a short downtime, and if the new version does not start, the old one is not left running: go back to the previous image tag.
  * *On and off:* OpenTofu creates the service with desired count 0 and ignores later changes to it. It is switched on (1) and off (0) outside OpenTofu, together with RDS.
  * *Image:* ECR repository `youtube-clone-backend`, with immutable tags. It keeps the last 5 images. The variable `api_image_tag` chooses the one to run.
  * *Health check:* ECS container health check (no ALB). The image must explicitly include `curl` (or `wget`), since slim Java images usually lack both. Command: `CMD-SHELL curl -f http://localhost:8080/api/actuator/health/liveness || exit 1`, with a `startPeriod` of 90 s for JVM startup (about 20 s measured locally with 0.5 CPU). Liveness does not check the database, so ECS does not restart a running API over and over while RDS is down. Starting the API does need the database (Flyway). Only `/actuator/health` and `/actuator/health/liveness` are public; no other actuator endpoint is exposed.
* **Ingress (API Gateway HTTP API):**
  * Routes: `ANY /api/{proxy+}` **and** `ANY /api` (`{proxy+}` does not match the bare `/api`), both to the same integration.
  * Integration: `HTTP_PROXY`, `connection_type = VPC_LINK`, `integration_uri` = the **Cloud Map service ARN**. The VPC Link lives in the public subnets with its own security group (the one the ECS SG trusts).
  * The `/api` prefix reaches the container unchanged, so Spring Boot runs with `server.servlet.context-path=/api`.
  * Cloud Map: private DNS namespace plus a service with an **SRV record** (routing policy `MULTIVALUE`, short TTL). The ECS service registers with `service_registries` including the container port. The private namespace creates a Route 53 private hosted zone (~$0.50/month).
  * Throttling is per route/stage only: **10 requests per second with a burst of 20**, set as the default of the stage and shared by all visitors. Requests over the limit get a 429 and do not reach the API. AWS applies it as an approximate target, so it reduces abuse but is not a spending cap. Per-user limits live in the application.
  * **Accepted risk:** the default endpoint is public, because CloudFront uses it as its origin (section 4), so anyone can call it without CloudFront. Authentication, application limits and throttling still apply there. A protection added only to CloudFront, such as a WAF, could be bypassed this way.
* **Database (RDS PostgreSQL `db.t4g.micro`, Single-AZ):**
  * Engine: the PostgreSQL major version of requirements §2.
  * Placed in the public subnets but with `publicly_accessible = false`.
  * T4g instances run in Unlimited CPU credit mode, so sustained CPU use is billed as surplus credits. A CloudWatch alarm notifies the `alerts` topic (section 5.3): `AWS/RDS` `CPUSurplusCreditsCharged` > 0, period 300 s (RDS publishes it every 5 minutes), `treat_missing_data = notBreaching` because the database is often stopped.
  * The alarm fires when credits are already being billed, not before: AWS bills the surplus above what the instance earns in 24 hours, or all of it when the instance stops. **Accepted limit:** the surplus billed by stopping the instance (about $0.36 at most) may send no email, because a stopped instance publishes no metrics.
  * DB subnet group across 2 AZs.
  * RDS SG allows ingress only from the ECS SG on 5432.
  * Storage: 20 GB gp3, encrypted with the AWS managed key (`aws/rds`).
  * No hidden costs: storage autoscaling, Enhanced Monitoring, Performance Insights and log exports are off, and RDS Extended Support is disabled (the API enables it by default).
  * Automated backups are kept for 1 day. The AWS Free plan rejects longer retentions when the instance is created, and AWS does not document the exact limit.
  * `skip_final_snapshot = true`, `deletion_protection = false`, `delete_automated_backups = true`, so `tofu destroy` needs no manual steps and leaves nothing billed. **Accepted risk:** destroying or replacing the instance deletes all its data and backups. Before applying, check that the plan does not replace it; if the data matters, take a manual snapshot first (it survives the destroy and is billed until deleted).

## 4. Storage, CDN, and Frontend Delivery
* **S3 Buckets (all private, Block Public Access on, ACLs disabled, SSE-S3, `force_destroy = true`):**
  * Every bucket policy denies non-TLS requests. In the two video buckets, incomplete multipart uploads are deleted after 1 day.
  * **Accepted risk of `force_destroy`:** destroying or replacing a bucket deletes all its files. There is no versioning and no other copy, so check first that the plan does not do it by mistake.
  * `frontend-hosting`: the static files of the React + TypeScript + Vite single-page build (`docs/frontend-spec.md` §1).
  * `raw-videos`: Presigned POST uploads under `raw/{videoId}.mp4`, and the dispatcher's claims under `claims/{videoId}`. **CORS** allows `POST` only from the site origin: the CloudFront domain in production (taken from the distribution's domain name) and `http://localhost:5173` for local development. Lifecycle and event notifications: `docs/worker-contract.md` §7.
  * `processed-videos`: HLS output and thumbnails, which never expire, stored under the prefix **`videos/{videoId}/`** so the CloudFront path `/videos/*` maps 1:1 to the bucket keys.
  * **Bucket policies for `frontend-hosting` and `processed-videos`:** allow the service principal `cloudfront.amazonaws.com` to `s3:GetObject` on `bucket/*` **and** `s3:ListBucket` on the bucket, with condition `StringEquals AWS:SourceArn = <distribution ARN>`. `ListBucket` makes a missing object return **404** instead of 403. Create the policy after the Block Public Access resource (`depends_on`) to avoid conflicting concurrent updates.
* **Amazon CloudFront (single distribution, OAC for both S3 origins):**
  * Origins use each bucket's **regional domain name** with OAC (`signing_behavior = always`, `sigv4`).
  * Price class `PriceClass_100`, the cheapest one: edge locations of North America and Europe. Visitors from other regions are served too, with more latency.
  * **HTTPS only:** the site and `/videos/*` redirect HTTP to HTTPS; `/api/*` rejects it with 403, because the request would already have sent its token unencrypted. The minimum TLS version is the one AWS fixes for the default `*.cloudfront.net` certificate (TLS 1.0); raising it needs a custom domain. Current browsers negotiate TLS 1.2 or 1.3.
  * **Accepted risk: downloads have no spending cap.** The first 1 TB and 10 million requests of each month are free; after that, about $0.085 per GB in the United States and Europe. 1 TB is about 3,000 full views of a 15-minute video in 720p. The Budget only sends emails, with delay, and the API Gateway throttling does not cover the videos. The manual brake is to disable the distribution, which switches off the site and the videos.
  * **Default `(*)` → `frontend-hosting`:** cache policy `Managed-CachingOptimized`.
    * Video page is `/watch?v=<id>`.
    * A **CloudFront Function (viewer-request, `cloudfront-js-2.0`)** attached to this behavior only, with the rewrite rule of `docs/frontend-spec.md` §6: any path whose last segment has no file extension, `/` included, is rewritten to `/index.html`. Paths with a file extension are not rewritten. Do not set `default_root_object`; the function handles `/`.
    * Response Headers Policy: HSTS (1 year, without subdomains), `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: strict-origin-when-cross-origin`, a minimal CSP (`frame-ancestors 'none'; base-uri 'self'; object-src 'none'`) and `Cross-Origin-Opener-Policy: same-origin-allow-popups`. The value `same-origin` would break the pop-up sign-in of `docs/frontend-spec.md` §3. T6.10 completes the CSP.
    * **No global Custom Error Responses** (403/404 → `index.html`), because they apply to the whole distribution and would mask real API and HLS errors.
  * **`/api/*` → API Gateway** (custom origin: the API's default endpoint, HTTPS only, TLS 1.2; viewer protocol HTTPS only; all HTTP methods allowed):
    * Cache policy: `Managed-CachingDisabled`. With it, CloudFront does not cache the 404 and 5xx errors of the API either.
    * No Response Headers Policy: the answers of the API pass unchanged.
    * Origin request policy: **`Managed-AllViewerExceptHostHeader`** (forwards `Authorization` without forwarding the viewer `Host`, which makes API Gateway return 403). API Gateway then sees its own host and the original `Authorization` header.
    * The `/api` prefix reaches the origin unchanged (hence Spring `context-path=/api`).
  * **`/videos/*` → `processed-videos`:**
    * Cache policy `Managed-CachingOptimized`.
    * Response Headers Policy with HSTS, `nosniff` and CORS (`GET`/`HEAD`/`OPTIONS`, `origin_override = true`) allowing only the **local development origin** (`http://localhost:5173`). In production the site and the videos share the CloudFront domain, so `hls.js` requests are same-origin and need no CORS; requests from any other origin receive no CORS header.

## 5. Asynchronous Video Pipeline (Event-Driven)
A dispatcher Lambda queues each accepted upload and starts an FFmpeg worker on Fargate Spot. Their behavior, message formats, output keys and permissions are in `docs/worker-contract.md`; this section lists the AWS resources and how they connect.

### 5.1 Queues (SQS)
Two Standard queues, each with its own DLQ and DLQ alarm (5.2 step 4):
* `jobs`: one message per accepted upload, read by the worker. Format: `docs/worker-contract.md` §2.
* `status`: status messages for the backend (`PROCESSING_STARTED`, `TRANSCODE_COMPLETE`, `TRANSCODE_ERROR`). Format: `docs/worker-contract.md` §6.

### 5.2 Flow
1. **Triggers of the dispatcher Lambda:**
   * `s3:ObjectCreated:Post` on `raw-videos` (prefix `raw/`, suffix `.mp4`).
   * An EventBridge **rule** with `rate(5 minutes)`. It is not EventBridge Scheduler: a rule needs no extra role. It is paused and resumed outside OpenTofu (`docs/setup.md` §4 step 15), so its code does not set `state`. Editing the rule can resume it.
   * Both invoke the Lambda asynchronously, allowed by Lambda resource-based permissions: `s3.amazonaws.com` only for the ARN of `raw-videos` **and** this account, because the ARN of a bucket has no account ID; `events.amazonaws.com` only for the ARN of the rule.
   * **No loop:** the dispatcher writes only under `claims/`, with PUT, and the worker cannot write to `raw-videos`.
   * **Order:** the two permissions are created after the worker and the alarms, and the triggers after the permissions, so an apply that stops halfway leaves nothing active without its alarms.
2. **Dispatcher Lambda** (Python, zip package):
   * Behavior: `docs/worker-contract.md` §2.
   * IAM: exactly the dispatcher permissions of `docs/worker-contract.md` §7, nothing else.
   * **No reserved concurrency:** AWS does not allow reserving capacity in accounts with the minimum quota of 10. Reserving 0, which blocks the function, does work there: it is the emergency stop of `docs/setup.md` §4. Two runs at the same time can start more than one worker, which is safe (`docs/worker-contract.md` §2).
   * No VPC: it does not use the database, and in a VPC it would need a NAT Gateway.
   * Failure handling: the asynchronous invocation's **OnFailure destination is the `alerts` SNS topic** (section 5.3). When an invocation fails after its 2 retries, Lambda publishes the event to the topic with the dispatcher's role, and the admin receives it by email. It covers configuration, S3, SQS and code errors, and has no CloudWatch alarm. If the cause persists, every scheduled run sends its own email.
   * A worker that cannot be started is **not** an invocation failure. The alarm on the age of the `jobs` queue covers it (step 4).
3. **Worker** (FFmpeg container):
   * Behavior, validation and output: `docs/worker-contract.md` §3 to §5. It writes to `processed-videos` under `videos/{videoId}/`.
   * Image in its own ECR repository, `youtube-clone-worker`, with immutable tags. It keeps the last 3 images. The variable `worker_image_tag` chooses the one to run. ECS task definition for Fargate, started with `RunTask` on the `FARGATE_SPOT` capacity provider of the cluster. Size: **4 vCPU / 8 GB RAM**, chosen in spike 6 because it takes 47% less time than 2 vCPU / 4 GB for almost the same cost. Disk and `stopTimeout`: `docs/worker-contract.md` §3 and §7.
   * Two roles: an execution role (ECR pull, CloudWatch Logs) and a task role with exactly the worker permissions of `docs/worker-contract.md` §7.
   * Network: public subnets with an auto-assigned public IPv4 (there is no NAT Gateway, so this is how it reaches ECR, S3 and SQS), and its own security group with no ingress rules and open egress.
4. **SQS** (encryption: SSE-SQS, the SQS-owned key)**:**
   * `jobs`: `visibility_timeout_seconds = 300` (the worker renews it while it works), redrive to its DLQ with `maxReceiveCount = 3`. Long polling (`receive_wait_time_seconds = 20`). It keeps messages 1 day, which also bounds how long a worker that fails before reading the queue can be started again; a message that expires is deleted and does not go to the DLQ. Its DLQ keeps them 14 days, so at least 13 are left when one arrives.
   * `status`: `visibility_timeout_seconds` greater than the consumer's processing time (e.g. 60), long polling (`receive_wait_time_seconds = 20`), redrive to its DLQ with `maxReceiveCount = 5`. The queue and its DLQ keep messages 14 days, the maximum of SQS, so the results wait while the API is switched off. Their age counts from when they were first sent: a message that waited 7 days in `status` has 7 left in the DLQ. **Accepted risk:** after 14 days without the API, pending results are deleted without a warning (`docs/setup.md` §4 step 9). Sending a message back from a DLQ restarts its age. No resource policy: only the dispatcher and worker roles can send to it, through their IAM policies.
   * A message moves to the DLQ when it would be received more times than `maxReceiveCount`. **CloudWatch Alarm** on each DLQ: `AWS/SQS` `ApproximateNumberOfMessagesVisible` > 0, statistic `Maximum`, period 60 s, `treat_missing_data = notBreaching`, action = the `alerts` topic only for `ALARM`. Until the DLQ is empty again, new messages send no other email.
   * **CloudWatch Alarm** on the age of `jobs`: `AWS/SQS` `ApproximateAgeOfOldestMessage` > 7200 s (2 h), statistic `Maximum`, period 300 s, `treat_missing_data = notBreaching`, action = the `alerts` topic only for `ALARM`, so an incident normally sends one email. It sends another if the alarm returns to `OK` and fires again. Its limits: `docs/worker-contract.md` §7. The triggers of step 1 must not exist without it: a failed `RunTask` would warn nobody.
5. **Consumer (Spring Boot, reads `status`; SQS library: requirements §2):**
   * Standard SQS is at-least-once and unordered, so the consumer is **idempotent** and applies **monotonic transitions** (section 6).
   * Unknown `videoId`: log, acknowledge and discard (never retry into the DLQ).
   * Before each receive it checks the database. While the database is down it does not read the queue, so an outage does not use up the attempts of good messages.
6. **Cleanup job:** the backend `@Scheduled` job of `docs/limits-and-abuse.md` §4. Its updates are conditional, so two instances briefly overlapping are harmless.

### 5.3 Alerts
One SNS topic `alerts` in the `main` stack with an email subscription (variable `alert_email`, the admin's address, registered in `docs/setup.md`; the subscription must be confirmed from the email). It is used by the two DLQ alarms, the alarm on the age of `jobs` (section 5.2 step 4), the RDS CPU credit alarm (section 3) and, directly, as the OnFailure destination of the dispatcher Lambda (section 5.2 step 2). Video owners get no email; they see failures in the application. The Budget does not use this topic (it has its own email notifications).

The RDS alarm also notifies when it returns to `OK`. The topic has no KMS encryption: CloudWatch cannot publish to a topic that uses the default SNS key, a customer-managed key is ruled out (section 1), and the messages carry no secrets.

## 6. Video State Rules
Video states, their allowed transitions and how they are enforced in SQL: `docs/data-model.md` §4. The cleanup job that marks unfinished videos `FAILED`: `docs/limits-and-abuse.md` §4.

## 7. Infrastructure as Code & CI/CD
* **Remote state:** one S3 bucket created by the `bootstrap` stack, OpenTofu 1.10+ native locking (`use_lockfile = true`), SSE-S3. State keys: `bootstrap/terraform.tfstate` and `main/terraform.tfstate`. The `bootstrap` stack starts with local state (never committed) and is migrated to the bucket once the bucket exists. The bucket is tightly restricted because a state file can hold sensitive values, although the RDS password is kept out of it (next point).
* **Generated secrets:** the RDS password is stored only in the SSM parameter `/youtube-clone/db-password` (SecureString, default key). It is generated with an ephemeral resource (`hashicorp/random` provider) and passed through write-only arguments, so it is never written to the state or the plan; this needs OpenTofu 1.11+ in `main`. RDS reads it back from SSM, so running `tofu plan` on `main` needs permission to read and decrypt that parameter. To rotate it, increase `database_password_version`, apply and restart the API task. Outputs carrying secrets must be `sensitive = true`; never log or duplicate them.
* **GitHub Actions via OIDC (no static keys), two roles.** The trusted repository is set with the variables `github_owner`, `github_owner_id`, `github_repo` and `github_repo_id` of the `bootstrap` stack (values: `docs/setup.md` §5). Both roles require `aud = sts.amazonaws.com`. GitHub emits the `sub` claim with the immutable numeric owner and repository IDs (`<owner>@<owner-id>/<repo>@<repo-id>`), so the trust policies must match that exact string. The IDs also stop a renamed or deleted-and-recreated owner or repository from inheriting the trust. If GitHub stops emitting IDs in `sub`, role assumption fails until the policies are updated.
  * **`app-deploy` role:** `sub = repo:<owner>@<owner-id>/<repo>@<repo-id>:ref:refs/heads/main`. Permissions (granted in Phase 7, T7.1): ECR push, `ecs:RegisterTaskDefinition`, `ecs:UpdateService`, `iam:PassRole` only for the task and execution roles, S3 sync and CloudFront invalidation on the frontend bucket.
  * **`infra` role:** `sub = repo:<owner>@<owner-id>/<repo>@<repo-id>:environment:infra`. The GitHub Environment `infra` requires **manual approval**. Since `tofu apply` creates IAM resources, this role is effectively admin: the approval gate, a permissions boundary and the exact `sub` are the mitigations.
* **CI roles: names and permissions (decided).** Roles are named `youtube-clone-app-deploy` and `youtube-clone-infra`. The OIDC provider is `https://token.actions.githubusercontent.com` with client id `sts.amazonaws.com`. Trust policies use `StringEquals` (no wildcards) on both `aud` and `sub`.
  * `youtube-clone-app-deploy` starts with **no permissions**; they are added in Phase 7 (T7.1) once ECR, ECS and CloudFront exist.
  * `youtube-clone-infra` permissions: the managed policy `PowerUserAccess` (it already covers S3, including the `main/*` state and lock file in the state bucket) plus an inline IAM policy limited to roles and policies named `youtube-clone-*` (create, update, tag, delete, attach/detach, inline policies, and `iam:PassRole` only to `ecs-tasks` and `lambda`). **Every IAM role or policy created by `main` must be named `youtube-clone-*`.**
  * `youtube-clone-infra` permissions boundary: an Allow on everything plus explicit Deny on: any IAM action on the two CI roles, the OIDC provider and the boundary policy itself (`youtube-clone-infra-boundary`, otherwise the role could rewrite its own limits through `iam:CreatePolicyVersion`), `iam:CreateUser` and access keys, changes to the state bucket's configuration or deletion, **writes and deletes on the `bootstrap/` keys of the state bucket** (only `main/` is writable by this role), changes to AWS Budgets, and Organizations and account-level actions.
  * **Limits of this design:** the boundary protects the bootstrap resources. It does not stop the `infra` role from creating other powerful `youtube-clone-*` roles, so it remains effectively an admin role; the manual approval on the `infra` environment and the exact `sub` are the real protection.
* **Operational controls:** CloudWatch log retention 7 days; ECR lifecycle policy for untagged/old images.

## 8. Identity, Configuration & Security Notes
* Spring Security Resource Server validates signature (Google JWKS), **issuer** (`https://securetoken.google.com/<project-id>`) and **audience** (`<project-id>`).
* **Configuration vs secrets:** non-secret configuration (Firebase project ID, bucket names, queue URL, region) is passed as environment variables in the task definition. Secrets are stored in SSM Parameter Store and injected through the task definition's `secrets` field. The admin Firebase UID list (`docs/limits-and-abuse.md` §2) is an SSM parameter injected the same way.
* **Backend environment variables** (the same names locally and in the task definition). The values a person must provide are in `docs/setup.md` §5:

  | Variable | Value | Source in ECS |
  |---|---|---|
  | `DB_URL` | JDBC URL of the database. In ECS: `jdbc:postgresql://<endpoint>:5432/youtube_clone?sslmode=require` (below) | Environment |
  | `DB_USERNAME` | Database user | Environment |
  | `DB_PASSWORD` | Database password | SSM SecureString (section 7), `secrets` field |
  | `AWS_REGION` | `us-east-1` | Environment |
  | `RAW_BUCKET` | Name of `raw-videos` | Environment |
  | `PROCESSED_BUCKET` | Name of `processed-videos` | Environment |
  | `STATUS_QUEUE_URL` | URL of the `status` queue | Environment |
  | `FIREBASE_PROJECT_ID` | Firebase project ID (issuer and audience, below) | Environment |
  | `ADMIN_FIREBASE_UIDS` | Admin Firebase UIDs, separated by commas | SSM parameter `/youtube-clone/admin-firebase-uids` (`String`: a UID is not a credential), `secrets` field |
* **Database TLS:** RDS for PostgreSQL 15 and later rejects unencrypted connections by default (`rds.force_ssl = 1`). `sslmode=require` makes the driver refuse them too, instead of its default `prefer`. It encrypts but does not verify the server certificate; `verify-full` would need the RDS CA bundle in the API image. Accepted because the database is private and only the API can reach it. Locally `DB_URL` has no `sslmode`: the PostgreSQL container has no TLS.
* ECS uses **two roles**:
  * **Execution role** (used by ECS to start the task): ECR pull, CloudWatch Logs, and `ssm:GetParameters` on the app parameters, because secrets declared in the task definition's `secrets` field are resolved at task start by this role, not by the task role.
  * **Task role** (used by the application, least privilege): `s3:PutObject` on `raw-videos/raw/*` (needed for the presigned POST to be valid); `s3:DeleteObject` on `processed-videos/videos/*` and `s3:ListBucket` on `processed-videos` (to find and delete the files of a deleted or rejected video); and `sqs:ReceiveMessage`, `sqs:DeleteMessage`, `sqs:GetQueueAttributes` on the `status` queue. It needs no read access to `raw-videos`: the cleanup job does not look in S3.
* Presigned POST policy conditions: `bucket`, fixed `key`, `content-length-range` (upper bound = the file size limit of `docs/limits-and-abuse.md` §1 and §2, not the declared size), `Content-Type`, `success_action_status`, the exact values of the `x-amz-meta-*` fields of `docs/worker-contract.md` §2 (required by `docs/limits-and-abuse.md` §5), `x-amz-algorithm`, `x-amz-credential`, `x-amz-date`, `x-amz-security-token`, and an expiration of 15 minutes. Every form field sent (except `file`, `policy` and `x-amz-signature`) must have a matching condition, and `x-amz-security-token` must be both a form field and a condition (the task role uses temporary credentials). The `file` field goes last in the form.
* S3 CORS on `raw-videos` is only a browser convenience (response readability for one origin); it is not an access control. The real controls are the signed policy and the least-privilege role.

## 9. Estimated Monthly Cost
| Item | Approx. USD |
|---|---|
| RDS `db.t4g.micro` + storage | 12-15 |
| Fargate Spot API task (0.5 vCPU / 1 GB) | 5-8 |
| Public IPv4 | ~3.6 |
| Cloud Map private DNS namespace (Route 53 hosted zone) | ~0.5 |
| API Gateway HTTP API | usage-based: 1.00 per million requests, no fixed cost |
| CloudFront | usage-based: free up to 1 TB and 10 million requests a month, no fixed cost and no cap (section 4) |
| Alerts (SNS email and CloudWatch alarms) | ~0.1 per alarm; free up to 10 alarms and 1,000 emails a month |
| S3, logs, SQS, Lambda, ECR | ~2. The dispatcher adds about 0.01: 8,640 scheduled runs a month, within the free tier of Lambda |
| Worker (Fargate Spot, 4 vCPU / 8 GB, FFmpeg) | usage-based: ~0.007 per 15 min video, so ~0.30 a month at the 600 min brake of `docs/limits-and-abuse.md` §1. Admin videos are outside the brake: ~0.03 for one of 60 min (projected) |
| **Total (excluding the worker)** | **~25** |

RDS free tier eligibility depends on account age and the current AWS free tier terms; verify for your account.

The worker cost is an estimate from the task times of spike 6 and the Spot prices of December 2026 (vCPU, memory and public IPv4), not from a bill. Each retry adds up to the cost of another conversion. Details: `spikes/transcode/README.md`.

RDS CPU credits are not in the table: sustained CPU use above the baseline costs $0.075 per vCPU-hour, with no cap (section 3).

RDS is the largest fixed cost. **Decided:** RDS and the API are switched off together when they are not in use, the API first, and switched on in the opposite order (`docs/setup.md` §4 step 9). AWS starts a stopped instance again after 7 days, so a longer pause needs stopping it again.
