# Implementation Plan: Cloud-Native YouTube Clone

This file only orders the work. Rules are in `AGENTS.md`, design in `docs/architecture.md` (arch), requirements in `docs/requirements.md`.

## Progress

| Phase | Status | Tasks done |
|---|---|---|
| 1. Bootstrap stack | ✅ Done | 5 of 5 |
| 2. Backend, data and frontend specs | ✅ Done | 7 of 7 |
| 3. Backend | ✅ Done | 8 of 8 |
| 4. Infrastructure | ✅ Done | 8 of 8 |
| 5. Transcoding pipeline | 🔄 In progress | 3 of 4 (spike 6 done) |
| 6. Frontend | ⬜ To do | 0 of 4 |
| 7. CI/CD and hardening | ⬜ To do | 0 of 4 |
| 8. Social features | ⬜ To do | Not split into tasks yet |

**Next task:** T5.4 Dispatcher triggers.

**Marks:** ✅ done, 🔄 in progress, ⬜ to do. A box is checked only when it is finished and verified.

## Rules for every task

* A task is done only when its **Done when** criteria are verified with real command output.
* **Variables:** a task that adds, changes or removes a variable is not done until `docs/setup.md` and the matching example file are updated in that same task (`AGENTS.md`, "Configuration values"). The pending tasks that are expected to create variables repeat it.

## Work before Phase 1

- [x] Repository, `.gitignore`, `AGENTS.md`, `CLAUDE.md` and the design documents committed
- [x] Spikes 1 to 5 run and destroyed; findings merged into the architecture, code kept in `spikes/` as reference

Note: the spikes did not verify the CloudWatch alarm → SNS email path. T4.7 verified it; the full acceptance check 7, with a real message in a DLQ, belongs to Phase 5.

---

## ✅ Phase 1: Bootstrap stack

Applied manually, once.

### ✅ T1.1 State bucket

The existing bucket, adopted into `infra/bootstrap` as `aws_s3_bucket.state`. Ref: arch §2, `docs/setup.md` §4 steps 4 and 5.

- [x] Bucket imported by the user
- [x] `lifecycle { prevent_destroy = true }`
- [x] Versioning, Block Public Access, SSE-S3 and TLS-only policy
- [x] **Done when:** after the import, `tofu plan` shows only those settings as in-place updates or creations, and no destroy or replacement of the bucket

### ✅ T1.2 AWS Budget

The existing `youtube-clone-budget`, adopted as `aws_budgets_budget.monthly`. Ref: arch §2, `docs/setup.md` §4 step 5.

- [x] Budget imported by the user
- [x] Limit, three notifications and the user's email (`budget_email`) as subscriber
- [x] **Done when:** after the import, `tofu plan` shows no destroy or replacement, and any in-place update only aligns the budget with arch §2

### ✅ T1.3 GitHub OIDC provider and CI roles

Ref: arch §7, `docs/setup.md` §4 step 5.

- [x] Design reviewed by the user before writing code
- [x] Existing provider checked (client IDs and roles that trust it) and imported by the user as `aws_iam_openid_connect_provider.github`
- [x] Two CI roles, their trust policies and the permissions boundary
- [x] **Done when:** `aws iam get-role` shows both trust policies with the exact `aud` and `sub`, and the boundary is attached to `youtube-clone-infra`

Note: an AWS account can have only one OIDC provider per URL.

### ✅ T1.4 GitHub Environment and OIDC test

Ref: arch §7, `docs/setup.md` §4 step 6.

- [x] `infra` environment with required reviewers, created by the user
- [x] Test workflow `.github/workflows/oidc-test.yml`
- [x] **Done when:** both roles are assumed from the right context, the approval pause appears for `infra`, and assuming either role from another branch is denied

### ✅ T1.5 Bootstrap state location

Ref: arch §7, `docs/setup.md` §4 step 5.

- [x] State migrated to the bucket with `tofu init -migrate-state`
- [x] **Done when:** the stack initializes against the bucket and no `terraform.tfstate` remains in `infra/bootstrap`

---

## ✅ Phase 2: Backend, data and frontend specs

A design session with the user before any backend or frontend code. No code and no infrastructure in this phase. The deliverables are listed in the order they were made.

### ✅ D6 Limits and abuse

Output: `docs/limits-and-abuse.md`.

- [x] Upload slots per account and when a slot is released
- [x] Global minute brake: reservation at signing, settlement in each outcome, daily and monthly reset
- [x] 429 response and its message
- [x] Admin exemption by Firebase UID (where the config lives, never committed)
- [x] `uploads_enabled` switch and per-user `can_upload` flag: where they live and who changes them
- [x] Comment limits
- [x] Concurrency: how simultaneous requests cannot exceed slots or minutes

### ✅ D2 Data model

Output: `docs/data-model.md`.

- [x] Tables: users, videos, upload slots, minute reservations and counters
- [x] Timestamped event table(s) for views, likes and comments
- [x] Phase 8 tables: likes/dislikes and comments (designed here, built in Phase 8)
- [x] Indexes and constraints
- [x] Migrations approach

### ✅ D1 API contract

Output: `docs/api-contract.md`.

- [x] Endpoints, request/response shapes and error format (including the 429)
- [x] Public and authenticated endpoints
- [x] Upload flow (presigned POST), with the 15 min / 1 GB limits
- [x] Status values
- [x] Phase 8 endpoints: likes/dislikes and comments (designed here, built in Phase 8)

### ✅ D5 Worker contract

Output: `docs/worker-contract.md`.

- [x] Worker input (message format) and output (HLS 360p/720p, thumbnail, paths in S3)
- [x] ffprobe validation and what the worker reports in each outcome
- [x] Retries: 3 attempts, then DLQ
- [x] Open question answered: who detects a dead worker, who relaunches it and where the attempts are counted (§1)
- [x] One conversion per video, even with repeated S3 events
- [x] Late uploads are ignored
- [x] Duration limit per video, enforced without database access
- [x] Message types sent to the backend
- [x] Output file names confirmed against `docs/api-contract.md` §3

### ✅ D3 Frontend spec

Output: `docs/frontend-spec.md`.

- [x] Pages and flows: public list and watch (no login), Google login, upload, own videos (edit, delete)
- [x] Components, and how the app calls the API
- [x] Phase 8 UI (likes/dislikes, comments) marked as later

### ✅ D4 Build tool and tests

Output: `AGENTS.md`, "Build and test (D4)".

- [x] Backend build tool, test tooling and package structure
- [x] Frontend and worker build and test commands
- [x] Dispatcher and worker language: Python with `boto3`
- [x] Dispatcher and worker test tooling

### ✅ D7 Update the owning documents

Done after D1 to D6 were approved. The section numbers are the current ones.

- [x] Arch §5: MediaConvert replaced by the Fargate Spot worker, the `jobs` queue and the dispatcher with two triggers
- [x] Arch §5.1: messages of `docs/worker-contract.md` §6, without `occurredAt`
- [x] Arch §5.2: `maxReceiveCount` 3 on `jobs`; `status` written only through IAM roles
- [x] Arch §5.2 and §6: the 2-hour cron replaced by the cleanup job
- [x] Arch §7: `mediaconvert` removed from `iam:PassRole`
- [x] Arch §8: presigned POST of 15 min with the `x-amz-meta-*` fields
- [x] Arch §8: S3 permissions of the backend task role
- [x] Arch §9: cost of the worker instead of MediaConvert
- [x] Arch §4: Vite single-page build instead of the Next.js static export
- [x] Arch §4: rewrite rule of the CloudFront Function
- [x] Arch §4: development origin `http://localhost:5173` in both CORS configurations
- [x] Requirements §1 and §3.3: no MediaConvert and no failure email to the owner
- [x] Requirements §3.3: stuck videos refer to `docs/limits-and-abuse.md` §4
- [x] Requirements §4.1: "single task" refers to the API service
- [x] Requirements §2: React, TypeScript and Vite with CSS Modules
- [x] Requirements §3.4: the player is `hls.js`
- [x] Requirements §5: checks 3 and 6 updated
- [x] Requirements: moderation added; byte quota and 500 MB limit replaced by upload slots and processed minutes
- [x] Phase 2 decisions moved to the documents that own them

### Phase 2 done when

- [x] The user approves D1 to D6
- [x] D7 is applied
- [x] `AGENTS.md` has real commands instead of "TBD"

---

## ✅ Phase 3: Backend (local first)

### ✅ T3.1 Skeleton

Ref: requirements §2 (versions), arch §3 and §8, `AGENTS.md` D4.

- [x] Spring Boot, Spring Security and Flyway, with context path `/api` and only the health actuator
- [x] Local PostgreSQL and ElasticMQ in `backend/compose.yaml`
- [x] Configuration through environment variables
- [x] **Done when:** the app starts locally with `backend/compose.yaml` and `/api/actuator/health` is UP

### ✅ T3.2 JWT validation

Ref: arch §8.

- [x] **Done when:** tests reject wrong issuer, wrong audience and bad signature

### ✅ T3.3 Data model, state machine and settlement

Ref: `docs/data-model.md` §3 and §4, `docs/limits-and-abuse.md` §4.

- [x] **Done when**, tests cover:
  - [x] Duplicate and out-of-order messages
  - [x] `COMPLETE` after `FAILED`, and no downgrade from `READY`
  - [x] Every row of the settlement table
  - [x] Simultaneous messages settle a video only once

### ✅ T3.4 Upload endpoint with slots and minute reservation

Presigned POST with the approach of `spikes/spike2-java`. Ref: `docs/limits-and-abuse.md` §2 to §5, `docs/api-contract.md` §4, requirements §3.2, arch §8.

- [x] Upload in progress checked twice to avoid a deadlock (`docs/limits-and-abuse.md` §3)
- [x] **Done when**, tests show:
  - [x] Concurrent requests cannot exceed the upload slots or the minute brake
  - [x] The slot is **not** released on `FAILED`, only if the upload never completed
  - [x] Reserved minutes are settled as in `docs/limits-and-abuse.md` §4
  - [x] A simultaneous reservation and settlement of the same user do not deadlock, and slots and counters stay correct
  - [x] The decoded POST policy has every condition of arch §8, with the exact `x-amz-meta-*` values
  - [x] Signing tests use the fake credentials of the `local` profile, never real ones

Note: the rejection by the real S3 was verified in T4.5.

### ✅ T3.5 User and video endpoints

Ref: `docs/api-contract.md` §2, §3 and §5.

- [x] `GET /me`, `GET /me/videos`
- [x] `GET /videos`, `GET /videos/{id}`, `PATCH /videos/{id}`, `DELETE /videos/{id}`
- [x] `POST /videos/{id}/views`
- [x] **Done when**, tests show:
  - [x] Ownership is enforced by user id
  - [x] Visibility rules: 404 for a video the caller cannot see, 403 when changing someone else's public video
  - [x] The user is created and updated as in `docs/data-model.md` §5
  - [x] Deleting an unfinished video returns 409 `VIDEO_NOT_FINISHED`
  - [x] Views count at most once per user and video every 30 min

### ✅ T3.5b Admin endpoints

Admin list from `ADMIN_FIREBASE_UIDS` (arch §8). Ref: `docs/api-contract.md` §2 and §6, `docs/limits-and-abuse.md` §2 and §6.

- [x] `GET /admin/videos`, `PUT /admin/videos/{id}/moderation`
- [x] `PUT /admin/users/{id}/can-upload`
- [x] `GET /admin/settings`, `PUT /admin/settings`
- [x] **Done when**, tests show:
  - [x] Every `/admin/*` endpoint returns 401 `UNAUTHENTICATED` without a token and 403 `FORBIDDEN` to a UID outside the list
  - [x] The queue filters by status, lists only `READY` videos oldest first and carries `ownerCanUpload`
  - [x] Approving a rejected video returns 409 `MODERATION_FINAL`
  - [x] Moderating a video that is not `READY` returns 409 `VIDEO_NOT_READY`
  - [x] Rejecting deletes the converted files (S3 test double) and does not return the slot
  - [x] `canUpload = false` makes `POST /videos` return 403 `UPLOAD_NOT_ALLOWED`
  - [x] `uploadsEnabled = false` makes it return 503 `UPLOADS_DISABLED`, except for the admin

### ✅ T3.6 Status consumer and cleanup job

Ref: arch §5.2 steps 5 and 6, `docs/worker-contract.md` §6, `docs/limits-and-abuse.md` §4.

- [x] First step: Spring Cloud AWS 4.3.x checked and reported. Result: AWS SDK for Java v2 used directly (requirements §2)
- [x] **Done when**, tests against ElasticMQ confirm:
  - [x] Idempotency and the conditional behavior
  - [x] A `TRANSCODE_COMPLETE` of a deleted or rejected video deletes its converted files again, even if the message is repeated and does not change the state

### ✅ T3.7 Container image

Ref: arch §3 (health check).

- [x] **Done when:** the image builds, runs locally and its health check passes

---

## ✅ Phase 4: Infrastructure (`infra/main`)

Build modules incrementally; the user applies and verifies each one. The cost decisions are in arch §1, §3 and §9.

**Order:** T4.3, T4.5, T4.4, T4.6, T4.7. The API does not start without the names of the two video buckets (fixed in `infra/main/compute.tf`) and the URL of the `status` queue, so T4.5 came before switching it on.

### Decisions left from Phase 2

- [x] Metric of the RDS CPU alarm: `CPUSurplusCreditsCharged` (arch §3)
- [x] RDS and the API are switched off together when they are not in use (arch §9, `docs/setup.md` §4 step 9)

### ✅ T4.0 Bootstrap: `iam:PassRole` of the `infra` role

In `infra/bootstrap/ci_roles.tf`. Ref: arch §7.

- [x] `mediaconvert.amazonaws.com` removed from `iam:PassedToService`
- [x] **Done when:** the plan shows only an in-place update of the role's inline policy, and after the apply it allows `iam:PassRole` only to `ecs-tasks.amazonaws.com` and `lambda.amazonaws.com`

### ✅ T4.1 Network and `main` backend

Ref: arch §3 and §7, `docs/setup.md` §4 step 7.

- [x] S3 backend with the key `main/terraform.tfstate`
- [x] Network of arch §3
- [x] Security groups of the VPC Link, the API and the database (the worker one belongs to T5.2)
- [x] **Done when:** `tofu init` initializes against the bucket and `tofu plan` shows the network of arch §3

### ✅ T4.2 Data

Ref: arch §3 (database) and §7 (generated password).

- [x] RDS PostgreSQL
- [x] Generated password stored in an SSM SecureString

### ✅ T4.3 Compute

Ref: arch §3 and §8.

- [x] ECR, cluster and Spot service, created with desired count 0
- [x] Execution role and task role
- [x] Health check and log retention
- [x] **Done when:** the API starts on ECS and its health check passes

Note: verified with the image `2c75179`. The task reached `HEALTHY`, Flyway applied V1 on RDS and the API started in 38 s.

### ✅ T4.4 Ingress

API Gateway, VPC Link and Cloud Map. Ref: arch §3.

- [x] Public routes `/api` and `/api/{proxy+}`
- [x] Request limit
- [x] **Done when:** through the public URL, health and the public video list answer 200, and `/api/me` without a session answers 401

### ✅ T4.5 Storage and `status` queue

Ref: arch §4, §5.1 and §5.2 step 4.

- [x] `raw-videos` with its lifecycle, and CORS for the local development origin only (T4.6 adds the CloudFront domain)
- [x] `processed-videos`
- [x] `status` queue and its DLQ, without the alarm (T5.3)
- [x] **Done when:** against the real raw bucket, a POST signed by the backend succeeds, and S3 rejects a POST that omits or changes any `x-amz-meta-*` field (`docs/limits-and-abuse.md` §5)

Note: verified after T4.4 with `spikes/upload-check`. S3 also rejected another key and an empty file, and the accepted file arrived with its size and metadata.

### ✅ T4.6 CDN

Ref: arch §4, `docs/frontend-spec.md` §6, `docs/setup.md` §4 step 10.

- [x] `frontend-hosting` bucket
- [x] CloudFront distribution with OAC and its behaviors
- [x] Bucket policies
- [x] CloudFront Function
- [x] HTTPS only and security headers
- [x] CloudFront domain added to the raw CORS
- [x] Site address and Firebase authorized domain in `docs/setup.md` (no new variables)
- [x] **Done when**, through the CloudFront URL:
  - [x] `/` and a route without a file extension return a temporary test page; a missing file returns 404, not HTML
  - [x] `/api/*` returns 200 on health, and the API's own 401 and 404 JSON unchanged
  - [x] `/api/*` receives `Authorization` and accepts methods other than GET
  - [x] `/videos/*` returns a test file, and 404 for a missing one
  - [x] HTTP never returns content, and the site sends its security headers
  - [x] Reading either bucket directly returns 403
  - [x] The raw bucket accepts the CloudFront origin and `http://localhost:5173`, and no other

### ✅ T4.7 Alerts

Ref: arch §5.3 and §3 (RDS CPU alarm), `docs/setup.md` §4 step 11. The DLQ alarms belong to T5.3.

- [x] **First step:** alarm metric chosen with the user: surplus credits charged
- [x] `alerts` SNS topic with an email subscription (`alert_email`)
- [x] RDS alarm that notifies the topic when it fires and when it returns to normal
- [x] `alert_email` registered in `docs/setup.md` and in `infra/main/terraform.tfvars.example`
- [x] **Done when:**
  - [x] The email subscription is confirmed
  - [x] With the database stopped, the alarm is `OK`
  - [x] `CPUSurplusCreditsCharged` exists for the `youtube-clone` instance
  - [x] Setting the alarm to `ALARM` by hand sends an email, and its return to `OK` sends another

### Phase 4 done when

- [x] The deployed backend answers through CloudFront at `/api/...`

---

## 🔄 Phase 5: Transcoding pipeline

### ✅ Spike 6: FFmpeg on Fargate Spot (DONE)

Results and limitations: `spikes/transcode/README.md`.

- [x] Conversion time and memory with 2 and 4 vCPU
- [x] Cost, estimated from the billed time
- [x] Output size
- [x] A task stopped mid-conversion leaves no output, and a second run started by hand finishes
- [x] Final worker task size: 4 vCPU and 8 GB (`docs/worker-contract.md` §7)
- [x] Conversion timeout confirmed: twice the maximum duration (`docs/worker-contract.md` §3)
- [x] Projection for admin videos of 60 min and 5 GB
- [x] **User:** temporary AWS resources deleted

### ✅ T5.1 Dispatcher Lambda

Python, tests with pytest. It was applied together with T5.2. Ref: `docs/worker-contract.md` §2 and §7 (role), arch §5.2 step 2.

- [x] Dispatcher code and tests
- [x] Lambda function, without triggers until T5.4
- [x] Dispatcher role
- [x] `alerts` topic as OnFailure destination of the asynchronous invocation; no CloudWatch alarm for its failures
- [x] Register the variables of the dispatcher in `docs/setup.md`
- [x] **Done when:**
  - [x] The tests of `lambda/` pass
  - [x] The plan only adds 15 resources: 5 of this task (log group, role, its policy, function and OnFailure configuration) and 10 of T5.2
  - [x] On AWS, there is no reserved concurrency, and the OnFailure destination and the permissions are the expected ones
  - [x] An asynchronous invocation that fails sends an email (`docs/setup.md` §4 step 12)

### ✅ T5.2 Worker

FFmpeg container. Ref: `docs/worker-contract.md` §3 to §5 and §7 (resources and role), arch §5.2 step 3.

- [x] Dockerfile with the `base`, `test` and `final` stages of `AGENTS.md`
- [x] ECR repository
- [x] Fargate Spot task definition
- [x] Execution role and task role
- [x] Worker security group
- [x] Use the names of `infra/main/dispatcher.tf` for the task family and both roles: the dispatcher already has permissions on them
- [x] Add `WORKER_SECURITY_GROUP_ID` to the dispatcher, which fails without it
- [x] Register the variables of the worker in `docs/setup.md`
- [x] **Done when:**
  - [x] `docker run --rm youtube-clone-worker-test` passes with a normal, a vertical, a silent, a too long and a corrupt file
  - [x] A file that declares more duration than it has is published with its real duration
  - [x] A file replaced before or during the download is rejected, and two workers with the same video write the same files
  - [x] The complete local test passes, with an interruption and its retry (`AGENTS.md`, "Build and test")
  - [x] The resources exist on AWS, with an image of the worker in `worker_image_tag`

### ✅ T5.3 `jobs` queue and DLQ alarms

T4.5 already created `status` and its DLQ. Ref: arch §5.1, §5.2 step 4 and §5.3, `docs/setup.md` §4 step 14.

- [x] `jobs` queue with its DLQ, keeping messages 1 day, with the name of `infra/main/dispatcher.tf`
- [x] `status` queue keeping messages 14 days instead of 4, so the results wait while the API is off
- [x] Alarms of both DLQs (`jobs` and `status`)
- [x] Alarm when the oldest message of `jobs` is more than 2 h old. **Mandatory before T5.4:** without it, a failed `RunTask` would warn nobody
- [x] If it creates or changes variables, register them in `docs/setup.md`
- [x] **Done when:**
  - [x] The plan shows 5 to add (two queues and three alarms), 3 to change and 0 to destroy. The changes are the retention of `status` and the policies of the dispatcher and the worker, which depend on that queue and keep the same content, so the apply reported only 1 changed
  - [x] A worker started with the queue empty exits with code 0
  - [x] A message received 3 times lands in the DLQ of `jobs`, and its email arrives
  - [x] A message in the DLQ of `status` sends an email
  - [x] A message that waits more than 2 h in `jobs` sends an email

### 🔄 T5.4 Dispatcher triggers

Both target the dispatcher Lambda. Ref: arch §5.2 step 1, `docs/setup.md` §4 step 15.

- [ ] **First step:** check that the alarm on the age of `jobs` (T5.3) exists. Do not create the triggers without it
- [ ] S3 event notification on `raw/`
- [ ] EventBridge rule `rate(5 minutes)`
- [ ] **Done when:**
  - [ ] The plan shows 5 to add, 0 to change and 0 to destroy
  - [ ] The rule runs the dispatcher every 5 minutes, and with the queue empty no worker starts
  - [ ] With the rule paused, `tofu plan` shows no changes
  - [ ] An upload starts its conversion by itself

### Phase 5 done when

- [ ] The acceptance tests of `docs/worker-contract.md` §8 pass on AWS
- [ ] Test 5 includes the retry through SQS, which spike 6 did not test

---

## ⬜ Phase 6: Frontend

Depends on `docs/frontend-spec.md` (D3).

### ⬜ T6.1 Skeleton

`.gitignore` already covers Vite (`dist/`, `*.local`, `coverage/`). Ref: `docs/frontend-spec.md` §1.

- [ ] React, TypeScript and Vite single-page app
- [ ] Plain CSS with CSS Modules
- [ ] Create `frontend/.env.example`
- [ ] Register `DEV_SITE_ORIGIN` and every `VITE_*` variable in it and in `docs/setup.md`

### ⬜ T6.2 Auth

- [ ] Firebase login
- [ ] Token attached to API calls
- [x] **User:** add the CloudFront domain to the Firebase authorized domains (`docs/setup.md` §4 step 10)
- [ ] Complete the CSP of the site (arch §4) and check that the Google sign-in still works
- [ ] Register the Firebase web configuration in `docs/setup.md` and `frontend/.env.example`

### ⬜ T6.3 Upload flow

- [ ] Request the upload
- [ ] POST the file to S3
- [ ] Show status updates

### ⬜ T6.4 Library and player

- [ ] Video list
- [ ] Metadata editing
- [ ] `/watch?v=<id>` with hls.js

### Phase 6 done when

- [ ] The full flow works in the browser through CloudFront: log in, upload, wait for `READY`, play

---

## ⬜ Phase 7: CI/CD and hardening

### ⬜ T7.1 App deploy workflow

Uses the `app-deploy` role (arch §7).

- [ ] Decide the permissions for the worker image and the dispatcher code
- [ ] Build and push the API image, and update the ECS service
- [ ] Sync the frontend and invalidate CloudFront
- [ ] Build and push the worker image
- [ ] Update the dispatcher Lambda code
- [ ] Register every GitHub secret or variable it needs in `docs/setup.md`

### ⬜ T7.2 Infra workflow

Uses the `infra` role and environment (arch §7).

- [ ] **First step:** decide with the user how the plan runs on a pull request
  * The `infra` role trusts only the `infra` environment, and that environment accepts only the `main` branch
  * A job running for a pull request cannot enter it, so it cannot assume the role as configured
- [ ] Plan on pull request
- [ ] Apply after approval
- [ ] Register every GitHub secret or variable it needs in `docs/setup.md`
- [ ] Register there how the workflow receives the values of `terraform.tfvars`, which are not in git
- [ ] **Done when:** `tofu apply` works from the CI `infra` role with approval

### ⬜ T7.3 Destroy test

- [ ] `tofu destroy` of `main` from a clean deployment
- [ ] **Done when:** destroy completes without manual cleanup and the bootstrap stack is intact

Note: repeat it after major infra changes.

### ⬜ T7.4 Final acceptance checks

- [ ] Run the acceptance checks of requirements §5

---

## ⬜ Phase 8: Social features

Designed already, built here after the rest of the system works. Ref: requirements §3.5.

- [ ] Tables of likes, dislikes and comments (`docs/data-model.md` §6)
- [ ] Endpoints (`docs/api-contract.md` §7)
- [ ] Comment limits (`docs/limits-and-abuse.md` §7)
- [ ] UI (`docs/frontend-spec.md` §7)

---

## Later

Ideas outside the phases. Decide them with the user before starting.

* Export for the recommender, with anonymization (`docs/data-model.md` §7): its mechanism is not defined.
