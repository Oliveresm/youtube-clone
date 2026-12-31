# Implementation Plan: Cloud-Native YouTube Clone

This file only orders the work. Rules are in `AGENTS.md`, design in `docs/architecture.md` (arch), requirements in `docs/requirements.md`.

## Progress

| Phase | Status | Tasks done |
|---|---|---|
| 1. Bootstrap stack | ✅ Done | 5 of 5 |
| 2. Backend, data and frontend specs | ✅ Done | 7 of 7 |
| 3. Backend | ✅ Done | 8 of 8 |
| 4. Infrastructure | ✅ Done | 8 of 8 |
| 5. Transcoding pipeline | ✅ Done | 4 of 4 (spike 6 done) |
| 6. Frontend | 🔄 In progress | 3 of 11 |
| 7. CI/CD and hardening | ⬜ To do | 0 of 8 |
| 8. Social features | ⬜ To do | 0 of 5 |

**Next task:** T6.4 Home (Phase 6, frontend).

**Deadline:** the AWS free plan ends on **March 29, 2027**. Decide what to do before March 1 (T7.5), and finish before the end what needs AWS: T6.8, T6.10, T6.11 and Phase 7.

**Marks:** ✅ done, 🔄 in progress, ⬜ to do. A box is checked only when it is finished and verified.

## Rules for every task

* A task is done only when its **Done when** criteria are verified with real command output.
* **Variables:** a task that adds, changes or removes a variable is not done until `docs/setup.md` and the matching example file are updated in that same task (`AGENTS.md`, "Configuration values"). The pending tasks that are expected to create variables repeat it.
* **How to plan and work on a task:** `AGENTS.md`, "Working with the user".
* **Format of a pending task,** always in this order: Goal, Depends on and Enables, Includes, Not included, Needs (AWS, API, database and cost), Rules to respect, Steps, Automatic tests, Manual tests, Done when. Phases 1 to 5 keep their shorter format.
* **Size:** a task fits on one screen or a little more. If it grows, link the document that defines the detail instead of copying it. If it is still too large, split it.
* **Costs** are estimates from arch §9: the API and the database cost about $0.03 per hour switched on, and about $3 a month switched off, almost all of it the disk of the database.
* **A session with AWS** groups its tests: the database takes several minutes to start, and the API one or two more. How to switch both on and off: `docs/setup.md` §4 step 9.
* **Before every apply,** check that the plan does not destroy or replace the database or a bucket.

## Work before Phase 1

- [x] Repository, `.gitignore`, `AGENTS.md`, `CLAUDE.md` and the design documents committed
- [x] Spikes 1 to 5 run and destroyed; findings merged into the architecture, code kept in `spikes/` as reference

Note: the spikes did not verify the CloudWatch alarm → SNS email path. T4.7 verified it, and T5.3 verified the full acceptance check 7, with a real message in a DLQ.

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

## ✅ Phase 5: Transcoding pipeline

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

### ✅ T5.4 Dispatcher triggers

Both target the dispatcher Lambda. Ref: arch §5.2 step 1, `docs/setup.md` §4 step 15.

- [x] **First step:** check that the alarm on the age of `jobs` (T5.3) exists. Do not create the triggers without it
- [x] S3 event notification on `raw/`
- [x] EventBridge rule `rate(5 minutes)`
- [x] **Done when:**
  - [x] The plan shows 5 to add, 0 to change and 0 to destroy
  - [x] The rule runs the dispatcher every 5 minutes, and with the queue empty no worker starts
  - [x] With the rule paused, `tofu plan` shows no changes
  - [x] An upload starts its conversion by itself

### Phase 5 done when

- [x] The acceptance tests of `docs/worker-contract.md` §8 pass on AWS
- [x] Test 5 includes the retry through SQS, which spike 6 did not test

---

## 🔄 Phase 6: Frontend

Depends on `docs/frontend-spec.md` (D3). T6.1 to T6.9 are built on the user's computer; T6.8 adds one real upload.

### ✅ T6.1 Skeleton

**Goal:** an empty site that runs locally, with its header, routes, theme and tests. Every later page is built on it.

**Depends on:** nothing pending. **Enables:** T6.2 and the rest of Phase 6.

**Includes:** the `frontend/` project, header and footer, routes, "Página no encontrada", light and dark theme, the text file, the development proxy and the test tools.

**Not included:** sign-in and the avatar menu (T6.2), the sample video (T6.3), real page content (T6.4 to T6.9), deployment and CSP (T6.10).

**Needs:** no AWS. The local API only for manual test 3. Cost: $0.

**Rules to respect:**
* Stack, routes, header, theme and accessibility: `docs/frontend-spec.md` §1, §2 and §5
* Development proxy and its two modes: `docs/frontend-spec.md` §6
* Commands: `AGENTS.md`, "Build and test"
* Unknown route: shows "Página no encontrada"
* `DEV_SITE_ORIGIN` empty: local mode. Not a valid CloudFront address: Vite stops with a clear message, because the sign-in token will travel to it
* Port 5173 in use: Vite stops instead of choosing another one, which the raw bucket would reject

**Steps:**
- [x] Check the current stable versions and the Node.js version they need
- [x] Create `frontend/` with React, TypeScript, Vite and exact versions in the lockfile
- [x] Set up Vitest and Testing Library
- [x] Put the interface text in one file
- [x] Add the theme variables, the button and the saved choice. The script that avoids the flash is a separate file, so the CSP needs no exception for inline scripts
- [x] Add the header, the footer and the routes, with a placeholder in each page
- [x] Set up the proxy and the fixed port 5173
- [x] Create `frontend/.env.example` with `DEV_SITE_ORIGIN`
- [x] Update `docs/setup.md`: `DEV_SITE_ORIGIN` moves from §6 to §5, Node.js in §2, how to start the site in §3

**Automatic tests:**
- [x] Each route shows its page, and an unknown one shows "Página no encontrada"
- [x] The theme starts light, changes with the button and is remembered
- [x] `DEV_SITE_ORIGIN` accepts an empty value and a CloudFront address, and rejects the placeholder and any other address

**Manual tests (user):**
- [x] `npm run dev` and open `http://localhost:5173`: the header, the footer and the home page appear
- [x] Choose dark and reload: it stays dark, without a white flash
- [x] With the local API on, `http://localhost:5173/api/actuator/health` shows `UP`
- [x] Use only the keyboard: every link and button can be reached and shows its focus

**Done when:**
- [x] `npm ci`, `npm test` and `npm run build` finish without errors
- [x] The four manual tests give the expected result
- [x] `docs/setup.md` and `frontend/.env.example` have the new variable

### ✅ T6.2 Session and API client

**Goal:** sign in with Google, and one shared way to call the API with the token and show its errors.

**Depends on:** T6.1. **Enables:** every page that calls the API.

**Includes:** sign-in and sign-out, the avatar menu, the sign-in prompt of private pages, the API client and the error texts.

**Not included:** the content of the pages, and the CSP (T6.10).

**Needs:** the local API and database, and the Firebase project. No AWS. Cost: $0.

**Rules to respect:**
* Session, one retry after a 401, and where the token may go: `docs/frontend-spec.md` §3
* Error texts, and answers without a `code`: `docs/frontend-spec.md` §4, `docs/api-contract.md` §1
* Who sees "Administración": `isAdmin` of `GET /me` (`docs/api-contract.md` §5)
* The user closes the sign-in window: nothing changes and no error is shown

**Steps:**
- [x] **User:** add the CloudFront domain to the Firebase authorized domains (`docs/setup.md` §4 step 10)
- [x] **User:** check that `localhost` is there too, and copy the web configuration of the Firebase project
- [x] Add the Firebase SDK and its `VITE_*` variables, with a clear message if one is missing
- [x] Add the API client with the token, the retry and the errors by `code`
- [x] Add TanStack Query, the button, the avatar menu and the sign-in prompt
- [x] Register the variables in `frontend/.env.example`, and move them from §6 to §5 in `docs/setup.md`

**Automatic tests** (with a fake Firebase and a fake API):
- [x] The token is sent to `/api`, and no request goes out with a stored copy of it
- [x] A 401 refreshes the token once; a second 401 signs out
- [x] Each `code` shows its text; an unknown one, or none, shows the general message with a retry button
- [x] A private page asks for the sign-in and then continues

**Manual tests (user),** with `FIREBASE_PROJECT_ID` and your UID in `ADMIN_FIREBASE_UIDS` for the local API (`docs/setup.md` §3 and §5):
- [x] Sign in: your avatar and "Administración" appear, and stay after a reload
- [x] Sign out and open `/my-videos`: it asks you to sign in and then shows the page
- [x] Stop the API and reload `/my-videos`: the general error appears, not a blank page

**Done when:**
- [x] `npm test` and `npm run build` pass, and the manual tests give the expected result
- [x] The variables are in `docs/setup.md` and `frontend/.env.example`

### ✅ T6.3 Local test data

**Goal:** videos in every state in the local database, and a sample video, so that the pages can be tested without AWS.

**Depends on:** T6.2, because the videos belong to a user that has signed in. **Enables:** T6.4 to T6.6 and T6.9.

**Includes:** a SQL script in `backend/dev/`, a command that creates the sample video, and its use in local mode.

**Not included:** changes to the API or to its migrations, and any data for AWS.

**Needs:** the local API and database. No AWS. Cost: $0.

**Rules to respect:**
* Columns, checks and states: `docs/data-model.md` §3 and §4
* Names of the converted files: `docs/worker-contract.md` §5
* Local mode: `docs/frontend-spec.md` §6
* The sample video is never committed, and never goes in `public/`, which is published with the site
* The script is only for the database of `backend/compose.yaml`, and never runs by itself
* The cleanup job changes old unfinished videos (`docs/limits-and-abuse.md` §4), so their dates must be recent

**Steps:**
- [x] Write the script: every state, failure reason and moderation status; more than 20 public videos; a long title and a description with line breaks and HTML tags
- [x] Give part of the videos to the newest account that signed in (the database does not store the last sign-in) and the rest to an invented one. Running it again replaces its own videos
- [x] Create the sample with the FFmpeg of the worker image, in a folder that Git ignores
- [x] In local mode, serve that sample for every video id, and 404 for a missing file
- [x] Explain both commands in `docs/setup.md` §3, in Bash and PowerShell

**Automatic tests:**
- [x] The script runs twice on a database with every migration, and leaves the same videos

**Manual tests (user):**
- [x] Sign in, load the data and open `http://localhost:5173/api/videos`: it shows 20 videos and a `nextCursor`
- [x] Open the `playbackUrl` of one of them on port 5173: the playlist is downloaded

**Done when:**
- [x] Every row of the state tables of `docs/frontend-spec.md` §2 has a video, except "Subida recibida", which exists only in the tab that sent the file (T6.8)
- [x] `git status` does not show the sample video, and `npm run build` does not include it

### ⬜ T6.4 Home

**Goal:** the public list of videos, which anyone can see without signing in.

**Depends on:** T6.2 and T6.3. **Enables:** T6.5; T6.6 and T6.9 reuse its card and its list.

**Includes:** the video card, the grid, "Cargar más", and the loading, empty and error states.

**Not included:** the player (T6.5), and search or categories, which no document describes.

**Needs:** the local API and database, with the data of T6.3. No AWS. Cost: $0.

**Rules to respect:**
* Grid and card: `docs/frontend-spec.md` §2, "Home"
* Pagination: `docs/api-contract.md` §1. The cursor is never read or built by the page
* An owner without an avatar, or a thumbnail that fails: a neutral image, without moving the page

**Steps:**
- [ ] Add the formats of duration, views and relative date, in Spanish
- [ ] Add the card and the responsive grid
- [ ] Add the list with "Cargar más" and its states

**Automatic tests:**
- [ ] The formats, with 0, 1 and many views, and videos of more than one hour
- [ ] "Cargar más" adds the next page without repeating videos, and disappears on the last one
- [ ] Loading, empty and error states

**Manual tests (user):**
- [ ] Without signing in, the home page shows the videos, and "Cargar más" brings the rest
- [ ] Change the width of the window: from 1 column to 4
- [ ] Only approved videos appear

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T6.5 Watch page and player

**Goal:** play a video at `/watch?v=<id>`, with its information.

**Depends on:** T6.4. **Enables:** T6.9 (play on the spot), T8.3 and T8.4.

**Includes:** the player, the video information, the view count and the notice of a video that is not public.

**Not included:** likes and comments (Phase 8), and a quality selector: the quality is automatic.

**Needs:** the local API and database, with the data of T6.3. No AWS. Cost: $0.

**Rules to respect:**
* Player and page: `docs/frontend-spec.md` §2, "Watch"
* Who can see a video, and when there is a `playbackUrl`: `docs/api-contract.md` §3
* When a view counts: `docs/api-contract.md` §5. An error of this call never interrupts the video
* Missing `v`, or a 404: "Página no encontrada". Missing or damaged video files: an error in the player

**Steps:**
- [ ] Add the player with hls.js, and the native one where hls.js does not work
- [ ] Release the player when leaving the page or changing the video
- [ ] Add the information and the notice with the state
- [ ] Register the view when playback starts

**Automatic tests:**
- [ ] The view is sent once, also after a pause
- [ ] A description with HTML tags is shown as text, with its line breaks
- [ ] A video without `playbackUrl` shows its state instead of the player
- [ ] A missing video and a player error show their messages

**Manual tests (user):**
- [ ] Play the sample with sound, pause it and move to another point
- [ ] Reload after watching a public video: its views went up by 1
- [ ] Open one of your pending videos: you see the notice. In a private window: "Página no encontrada"

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result
- [ ] Safari is tested, or the task says that it was not

### ⬜ T6.6 My videos

**Goal:** owners see the state of their videos, edit them and delete them.

**Depends on:** T6.4 and T6.5. **Enables:** T6.7 and T6.8, which send the user here.

**Includes:** the list with its states, "Cargar más", editing, deleting and the automatic refresh.

**Not included:** "Reintentar subida" and the "Subida recibida" text (T6.8).

**Needs:** the local API and database, with the data of T6.3. No AWS. Cost: $0.

**Rules to respect:**
* Texts, actions and refresh: `docs/frontend-spec.md` §2, "My videos"
* Editing and deleting: `docs/api-contract.md` §5. Text limits: §4
* `VIDEO_NOT_FINISHED`, `VALIDATION_FAILED` and a video deleted in another tab: `docs/frontend-spec.md` §4
* The refresh keeps the pages already loaded, and does not erase what the user is typing

**Steps:**
- [ ] Add the list with the text and the actions of each state
- [ ] Add the edit form, with the errors next to each field
- [ ] Add the confirmation before deleting
- [ ] Add the refresh, and announce the changes of state

**Automatic tests:**
- [ ] Every row of both tables shows its text and only its actions
- [ ] It refreshes only with an unfinished video and the tab visible
- [ ] Editing, deleting and their errors

**Manual tests (user):**
- [ ] Compare the page with the tables: every state has the right text and buttons
- [ ] Edit a title and reload: the new one stays
- [ ] Delete a video: it asks first, warns about the slot and then removes it

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T6.7 Upload: form and checks

**Goal:** choose a video, check it in the browser and reserve the upload, without using a slot for a file that would be rejected.

**Depends on:** T6.2 and T6.6. **Enables:** T6.8.

**Includes:** remaining uploads and limits, file choice, reading its duration and size, the text fields and the request to `POST /videos`.

**Not included:** sending the file (T6.8).

**Needs:** the local API and database. No AWS. Cost: $0.

**Rules to respect:**
* Page: `docs/frontend-spec.md` §2, "Upload", steps 1 to 3
* Order of the checks and their errors: `docs/limits-and-abuse.md` §2
* Limits come from `GET /me`, never from the code of the page. The admin has others and no slots
* A double click sends one request

**Steps:**
- [ ] Show the remaining uploads, or why the user cannot upload
- [ ] Read and check the file before calling the API
- [ ] Add the form, and the request with its errors
- [ ] Keep the answer in memory for T6.8. The upload permission is never stored or logged

**Automatic tests:**
- [ ] Not an MP4, unreadable, too long, too large and exactly at the limit
- [ ] Each upload error of `docs/frontend-spec.md` §4 shows its text
- [ ] The form is hidden with no slots left or uploads not allowed, and the admin always sees it

**Manual tests (user):**
- [ ] Choose a text file renamed to `.mp4`: the page rejects it, and your uploads do not go down
- [ ] Choose a valid clip and send it: `/my-videos` shows it as unfinished
- [ ] Restart the API without admins and with `APP_UPLOADS_DAILYLIMIT=10m`, and use an account without unfinished uploads: "La demo llegó a su límite de videos" appears. Remove the variable afterwards

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T6.8 Upload: send and retry

**Goal:** send the file straight to S3 with a progress bar, and recover from an interrupted upload.

**Depends on:** T6.7. **Enables:** T6.10.

**Includes:** the upload, its progress, the warning when leaving, both retries (same page and `/my-videos`) and the "Subida recibida" text.

**Not included:** cancelling an upload, which does not exist on purpose (`docs/limits-and-abuse.md` §3), and resuming one from the middle.

**Needs:** the local API for almost everything. One session with AWS, the API and the database on, for the real upload: less than $0.05.

**Rules to respect:**
* Upload form, new permission and its errors: `docs/api-contract.md` §4. The file goes last and the fields do not change
* Page and texts: `docs/frontend-spec.md` §2, "Upload" and "My videos"
* Permission, retry window and deadline: `docs/limits-and-abuse.md` §3
* The Firebase token is never sent to S3

**Steps:**
- [ ] Send the file, with progress and the warning when leaving
- [ ] Add "Reintentar", with a new permission for the same video
- [ ] Add the retry of `/my-videos`, which asks for the file and checks it again
- [ ] Show "Subida recibida" until the state changes

**Automatic tests** (with a fake S3):
- [ ] Every field is sent unchanged, the file is last and there is no `Authorization`
- [ ] Progress, network failure, rejection by S3 and success
- [ ] A retry does not reserve again; a closed window shows its text

**Manual tests (user):**
- [ ] Local: send a small clip. S3 rejects it, because the local permission is fake: the error and "Reintentar" appear
- [ ] AWS: switch the API on (`docs/setup.md` §4 step 9), set `DEV_SITE_ORIGIN` and upload a 30 s clip with the admin account. It goes from "Subida recibida" to "Procesando" and "Publicado", and it plays
- [ ] AWS: go offline in the browser tools during an upload, come back and retry: it finishes
- [ ] Switch the API and the database off (same step), and empty `DEV_SITE_ORIGIN`

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result
- [ ] The API and the database are off

### ⬜ T6.9 Admin page

**Goal:** the admin reviews videos, blocks accounts and switches uploads off from the site.

**Depends on:** T6.4 and T6.5. **Enables:** T6.11.

**Includes:** the three tabs, "Cargar más", the decisions, the switch of each owner and the general one.

**Not included:** managing admins, which is configuration (`docs/setup.md` §5), and showing the processed minutes, which no endpoint returns.

**Needs:** the local API and database, with the data of T6.3 and your UID in `ADMIN_FIREBASE_UIDS`. No AWS. Cost: $0.

**Rules to respect:**
* Tabs, actions and confirmations: `docs/frontend-spec.md` §2, "Admin"
* Endpoints and their errors: `docs/api-contract.md` §6. Rules: `docs/limits-and-abuse.md` §6
* Everyone else sees "Página no encontrada". The real protection is the API, not the page
* `MODERATION_FINAL` and `VIDEO_NOT_READY`: `docs/frontend-spec.md` §4
* A switch shows the value saved by the API: if the request fails, it goes back

**Steps:**
- [ ] Add the page, its access and the tabs
- [ ] Add play, approve, reject and delete
- [ ] Add both switches. An owner with several videos changes in all of them

**Automatic tests:**
- [ ] A visitor and a normal user do not see the page, and it does not call `/admin`
- [ ] Each tab shows only its actions; rejecting and deleting ask first
- [ ] The errors above, and a switch whose request fails

**Manual tests (user):**
- [ ] Approve a pending video: it changes tab and appears on the home page
- [ ] Reject another one: it asks first, and then only "Eliminar" is left
- [ ] Switch uploads off and reload: the switch stays off. Switch them on again

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T6.10 First deployment and CSP

**Goal:** publish the site on CloudFront by hand, with a CSP that allows only what the site uses.

**Depends on:** T6.8 and T6.9. **Enables:** T6.11 and T7.1b.

**Includes:** the final CSP, the commands to publish the build, and the guide.

**Not included:** automatic deployment (T7.1b) and a custom domain.

**Needs:** AWS, with the API and the database on, and an apply of `infra/main`. About $0.10.

**Rules to respect:**
* Response headers: arch §4. Hosting and cache: `docs/frontend-spec.md` §6
* CSP: no inline scripts and no general wildcards. It must allow the Google sign-in, the avatars, the raw bucket and the player
* `index.html` is uploaded last, so it never names a file that does not exist yet
* A wrong CSP can break the sign-in: the plan includes how to go back
* The plan must not replace the database or a bucket

**Steps:**
- [ ] List the addresses that the site really uses, and write the CSP in `infra/main/cdn.tf`. Correct its comment, which still names T6.2
- [ ] **User:** plan and apply. Expected: only the headers policy changes, 0 to destroy
- [ ] **User:** build and upload the site
- [ ] Update arch §4 with the final CSP
- [ ] Update `docs/setup.md`: how to publish the site, the PowerShell version of §4 step 8, and the lines that say that there is no web page. Update `README.md`

**Automatic tests:**
- [ ] `tofu fmt -check` and `tofu validate` pass, and so do the frontend tests

**Manual tests (user),** on the CloudFront address and with the console of the browser open:
- [ ] Sign in: the avatar and "Administración" appear, which confirms that your UID is still configured as admin
- [ ] Upload a 30 s clip and watch it: no CSP error in the console
- [ ] Reload `/watch?v=<id>` and `/my-videos`: they work. A file that does not exist answers 404
- [ ] `index.html` and `theme.js` answer with `no-cache`, and a file of `assets/` with one year
- [ ] Switch the API and the database off (`docs/setup.md` §4 step 9)

**Done when:**
- [ ] The manual tests give the expected result, and `tofu plan` shows no changes
- [ ] `docs/setup.md` is enough to publish the site again
- [ ] The API and the database are off

### ⬜ T6.11 Full test with two accounts

**Goal:** check on AWS, with a normal account, the slots and the moderation that until now only the admin account and the automatic tests have covered. The minutes are checked in local.

**Depends on:** T6.10. **Enables:** T7.3 and T7.4.

**Includes:** the full flow with both accounts, and the rejection of a file that is too large.

**Not included:** new features. A problem found here becomes its own fix.

**Needs:** AWS, with the API and the database on, and a second Google account. About $0.20.

**Rules to respect:**
* Limits, order of the checks and settlement: `docs/limits-and-abuse.md` §1 to §4. Moderation: §6
* The 3 slots last for the life of the account and the site cannot return them, so keep the order below
* The minutes cannot be seen on AWS: the database is private and no endpoint returns them

**Steps:**
- [ ] Write the exact commands and a table for the results
- [ ] Record the results here, without emails, UIDs or account IDs

**Automatic tests:**
- [ ] `./mvnw verify` passes: it covers the minutes, the settlement and simultaneous requests

**Manual tests (user),** with the normal account, unless it says admin:
- [ ] Upload A: only you and the admin see it. The admin approves it: it appears on the home page
- [ ] Upload B. The admin rejects it: it shows "Rechazado por el administrador" and stops playing (CloudFront can keep it for 1 h)
- [ ] Start C and cut it off. A new upload shows "Ya tienes una subida sin terminar"
- [ ] With the permission of C, send a file of more than 1 GB straight to S3: it answers `EntityTooLarge`
- [ ] C expires 2 h 10 min after it was created, and the next cleanup returns its slot. You can switch everything off meanwhile: the first cleanup runs 10 min after the API starts
- [ ] Upload D, then try another one: "Ya usaste todas tus subidas"
- [ ] The admin blocks the account, and then switches uploads off: `/upload` hides the form both times. Undo both
- [ ] Local, without admins and with `APP_UPLOADS_DAILYLIMIT=15m`: one upload uses it up, and another account sees "La demo llegó a su límite de videos"
- [ ] Switch the API and the database off

**Done when:**
- [ ] Every result is recorded, and each failure is fixed or has its own task
- [ ] The API and the database are off

### Phase 6 done when

- [ ] The full flow works in the browser through CloudFront: log in, upload, wait for `READY`, play

---

## ⬜ Phase 7: CI/CD and hardening

The repository is public, so **everything a workflow prints is public**: no account ID, ARN, UID or email in its logs, summaries or artifacts.

### ⬜ T7.0 Checks on pull requests

**Goal:** every pull request runs the tests of the project by itself, without access to AWS.

**Depends on:** T6.1. **Enables:** T7.1 and T7.2.

**Includes:** the tests of `backend/`, `frontend/`, `lambda/` and `worker/`, and `tofu fmt -check` and `tofu validate` of both stacks.

**Not included:** AWS, deployments and `tofu plan` (T7.2).

**Needs:** GitHub Actions, free in public repositories. No AWS. Cost: $0.

**Rules to respect:**
* Commands: `AGENTS.md`, "Build and test"
* Read-only permissions and no secrets, so a pull request from a fork gets nothing. Never `pull_request_target`
* `validate` uses `tofu init -backend=false`
* The build of `frontend/` stops without its `VITE_*` values: give it invented ones

**Steps:**
- [ ] Add the workflow, with one job per folder and exact versions of the actions
- [ ] Run each job only when its folder changes, without leaving a required check waiting forever
- [ ] **User:** make the checks required before a merge to `main`

**Automatic tests:**
- [ ] The same commands pass on the computer before the first push

**Manual tests (user):**
- [ ] Open a pull request: every check passes
- [ ] Break a test on purpose: its check fails and GitHub blocks the merge. Undo it

**Done when:**
- [ ] Both manual tests give the expected result
- [ ] The workflow has no secrets and no `id-token` permission

### ⬜ T7.1 Deploy: images and dispatcher

**Goal:** GitHub builds and pushes the images of the API and the worker, with the `app-deploy` role and no permanent keys.

**Depends on:** T7.0. **Enables:** T7.1b and T8.5.

**Includes:** the decision below, the permissions of the role and the workflow.

**Not included:** the frontend (T7.1b), infrastructure changes (T7.2b) and switching the API on: the workflow never does it.

**Needs:** AWS, with an apply of `infra/bootstrap` by the user. The API is on only for the last test. Less than $0.05.

**Rules to respect:**
* Role, trust and permissions: arch §7. A merge to `main` is what gives access to this role
* Tags cannot be reused: arch §3 and §5.2
* ECR keeps 5 images of the API and 3 of the worker. Pushing one on every merge could delete the one in use, so push only when its folder changes or by hand

**Steps:**
- [ ] **First step, with the user:** decide who chooses the version that runs, and the permissions for the worker image and the dispatcher code
  * Problem: `api_image_tag`, `worker_image_tag` and the zip of the Lambda belong to OpenTofu. If the workflow changed them on AWS, the next `tofu apply` would undo it
  * Recommendation: the workflow only pushes images. OpenTofu keeps choosing the version, and keeps updating the dispatcher
- [ ] Update arch §7 with the decision
- [ ] Add the minimum permissions in `infra/bootstrap/ci_roles.tf`
- [ ] **User:** plan and apply `infra/bootstrap` by hand. Expected: only the role changes, 0 to destroy
- [ ] Add the workflow, which runs the tests before pushing
- [ ] Register every GitHub secret or variable in `docs/setup.md`, and how to deploy a new version

**Automatic tests:**
- [ ] `tofu fmt -check` and `tofu validate` pass
- [ ] The workflow stops before pushing if a test fails

**Manual tests (user):**
- [ ] Run it from `main`: both images appear in ECR with the tag of the commit
- [ ] Run it from another branch: AWS denies the role
- [ ] Deploy the new API tag, switch the API on and check its health. Then switch it off
- [ ] The public log shows no account ID, also in the address of ECR

**Done when:**
- [ ] The manual tests give the expected result, and `tofu plan` of both stacks shows no changes
- [ ] The role has only the permissions of arch §7

### ⬜ T7.1b Deploy: frontend

**Goal:** publish the site from GitHub instead of by hand.

**Depends on:** T6.10 and T7.1. **Enables:** T8.5.

**Includes:** building, uploading and invalidating CloudFront.

**Not included:** a copy of the site for each pull request.

**Needs:** AWS. The API can be off. About $0.

**Rules to respect:**
* Cache and order of the files: `docs/frontend-spec.md` §6 and T6.10
* Permissions limited to the frontend bucket and the distribution: arch §7
* `VITE_*` values are public: GitHub variables, not secrets
* Old files of `assets/` stay for whoever has the page open. Decide with the user when to delete them

**Steps:**
- [ ] Add the permissions in `infra/bootstrap/ci_roles.tf`. **User:** plan and apply
- [ ] Add the job, after the tests and the build
- [ ] Register the GitHub variables in `docs/setup.md`

**Automatic tests:**
- [ ] The job stops before uploading if a test, the build or a missing variable fails

**Manual tests (user):**
- [ ] Merge a visible change of text: it appears on the site a few minutes later
- [ ] Sign in on the published site: the variables are right
- [ ] Undo the change with another merge: the site goes back

**Done when:**
- [ ] The manual tests give the expected result, and the log shows no private value

### ⬜ T7.2 Infra workflow: plan

**Goal:** see from GitHub what an infrastructure change would do, without publishing private values.

**Depends on:** T7.0. **Enables:** T7.2b.

**Includes:** the decision below, the plan and its summary.

**Not included:** applying (T7.2b), and `infra/bootstrap`, which is always applied by hand.

**Needs:** AWS, only to read. The API and the database can be off. About $0.

**Rules to respect:**
* `infra` role, environment and approval: arch §7
* A full plan contains the account ID and the email of the alerts. Show only the number of changes, and the name and action of each resource
* A saved plan is as private as the state: never a public artifact

**Steps:**
- [ ] **First step, with the user:** decide how the plan runs on a pull request
  * Problem: the `infra` role trusts only the `infra` environment, which accepts only the `main` branch. A job of a pull request cannot enter it
  * Recommendation: a pull request runs only `fmt` and `validate` (T7.0). The plan runs from `main`, by hand and with approval, so nobody else's code reaches a role that is almost an administrator
- [ ] Decide how the workflow receives the values of `terraform.tfvars`, which are not in git
- [ ] Update arch §7 with both decisions
- [ ] Add the workflow and its summary, which highlights any resource to destroy or replace
- [ ] Register the GitHub secrets and variables in `docs/setup.md`

**Automatic tests:**
- [ ] The summary, with an example plan that contains invented private values: none of them appears

**Manual tests (user):**
- [ ] Run it without changes: after your approval it shows 0 to add, change and destroy
- [ ] Search the public log for your account ID and your email: nothing appears

**Done when:**
- [ ] The manual tests give the expected result
- [ ] The result is the same as `tofu plan` on the computer

### ⬜ T7.2b Infra workflow: apply

**Goal:** apply an infrastructure change from GitHub, always with the approval of the user.

**Depends on:** T7.2. **Enables:** nothing; it completes the CI/CD of arch §7.

**Includes:** the apply of `infra/main`.

**Not included:** `tofu destroy`, and any apply of `infra/bootstrap`.

**Needs:** AWS. The API and the database can be off. About $0.

**Rules to respect:**
* **The apply never runs by itself.** It always waits for the user's manual approval, given after seeing the plan summary
* If the plan is no longer the one of the approved summary, the workflow stops and asks for a new review
* Only one run at a time. The lock of the state (arch §7) also protects it from an apply on the computer
* Limits of the role: arch §7

**Steps:**
- [ ] Add the job, which waits in the `infra` environment after the summary
- [ ] Compare the plan with the approved one before applying
- [ ] Explain in `docs/setup.md` how to review, approve and reject, and what to do if an apply stops halfway

**Automatic tests:**
- [ ] The comparison detects a different plan

**Manual tests (user),** with a small and free change, such as a description:
- [ ] Reject it: nothing changes on AWS
- [ ] Run it again and approve it: only that change is applied
- [ ] `tofu plan` on the computer shows no changes

**Done when:**
- [ ] `tofu apply` works from the CI `infra` role with approval
- [ ] Without approval, nothing is applied
- [ ] The public log shows no private value

### ⬜ T7.3 Destroy test

**Goal:** prove that `infra/main` can be deleted completely and created again.

**Depends on:** T6.11. If T7.5 decides to destroy, do both together. **Enables:** T7.4.

**Includes:** the destroy, the search for leftovers and, if AWS stays in use, the new deployment.

**Not included:** `infra/bootstrap`, which stays.

**Needs:** AWS. About $0.10. **It deletes every video, user and image, and nothing can be recovered.** The used slots are lost too, so every account starts again with 3.

**Rules to respect:**
* What must disappear by itself: requirements §4.2, arch §3 and §4
* `RunTask` starts the workers, not a service, so the destroy does not stop them and they can block it
* A new deployment has another CloudFront address, no images, and a subscription to the alerts to confirm again

**Steps:**
- [ ] Write the commands, and the list of what to check afterwards
- [ ] **User:** save what you want to keep
- [ ] **User:** pause the check and stop the workers (`docs/setup.md` §4, "Stop every conversion now")
- [ ] **User:** destroy, and check that nothing is left
- [ ] **User,** if AWS stays in use: deploy again with `docs/setup.md` §4 from step 7, including the Firebase domain, `DEV_SITE_ORIGIN` and the GitHub variables
- [ ] Correct `docs/setup.md` where it was not enough

**Automatic tests:** none: only a real destroy proves it.

**Manual tests (user):**
- [ ] The destroy ends without errors and without deleting anything by hand
- [ ] No bucket, database, repository, distribution or running task of `main` is left. Inactive task definitions can stay: they are free
- [ ] `tofu plan` of `infra/bootstrap` shows no changes
- [ ] If it was deployed again: sign in, upload and play a video. Then switch the API and the database off

**Done when:**
- [ ] Destroy completes without manual cleanup and the bootstrap stack is intact

Note: repeat it after major infra changes.

### ⬜ T7.4 Final acceptance checks

**Goal:** prove that the system meets the seven checks of requirements §5.

**Depends on:** T6.11, and T7.3 for check 5. **Enables:** the end of Phase 7.

**Includes:** a table with the evidence of each check, and repeating only what is missing.

**Not included:** new features.

**Needs:** AWS, with the API and the database on. About $0.10.

**Rules to respect:**
* Checks: requirements §5. Worker tests: `docs/worker-contract.md` §8
* Evidence already recorded: T4.4 (check 1), T4.5 and T6.11 (2), T4.6 (3), Phase 5 (4 and 6), T7.3 (5) and T5.3 (7)
* An email of an alarm can take 20 min: `docs/setup.md` §4 step 14

**Steps:**
- [ ] Compare each check with its evidence, and list what changed since then
- [ ] Repeat what is missing, in one session
- [ ] Record the results here, without private values, and update `README.md`

**Automatic tests:**
- [ ] Every test of the four folders passes on `main`

**Manual tests (user):**
- [ ] Check 3 with the real site: `/watch?v=<id>` loads, and a missing `.m3u8` and a missing video of the API answer 404, not HTML
- [ ] What the first step finds missing
- [ ] Switch the API and the database off

**Done when:**
- [ ] The seven checks have evidence with its date
- [ ] The API and the database are off

### ⬜ T7.5 End of the AWS free plan

**Goal:** decide what happens to the project before the free plan ends on **March 29, 2027**, so that nothing is lost and nothing is charged by surprise.

**Depends on:** nothing. **Decide before March 1, 2027.** **Enables:** T8.5, which needs AWS.

**Includes:** the decision, and carrying it out.

**Not included:** moving to another provider.

**Needs:** AWS. The cost depends on the option.

**Rules to respect:**
* When the plan ends, AWS closes the account. For 90 days it can be recovered by changing to the paid plan ([plans](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/free-tier-plans.html), [questions](https://aws.amazon.com/free/free-tier-faqs/)), but the database has to be restored from a copy ([reopening](https://docs.aws.amazon.com/accounts/latest/reference/manage-acct-reopening.html)). Do not let the date pass
* The plan also ends when the credits run out, which can be earlier
* The paid plan has no spending cap: the Budget only sends emails (arch §2)

**Steps:**
- [ ] **First step, with the user:** choose an option, after the user checks in the Billing console the end date of the plan, the credits left and when they expire

  | Option | Approximate cost |
  |---|---|
  | Save evidence (video and screenshots) and destroy `main` | Almost $0 |
  | Paid plan, switched on only for demonstrations | $3 a month plus use |
  | Paid plan, always on | $25 a month |

  Recommendation: the first one, together with T7.3, unless a live demonstration is needed.
- [ ] Prepare the steps of the chosen option
- [ ] **User:** carry it out before March 29, 2027
- [ ] Update arch §9, `docs/setup.md` and `README.md` with the final state

**Automatic tests:** none.

**Manual tests (user):**
- [ ] If it was destroyed: the evidence opens on the computer, and Billing shows no new cost two days later
- [ ] If it changed to the paid plan: Billing shows it, and the emails of the Budget still arrive

**Done when:**
- [ ] The decision is recorded before March 1, 2027
- [ ] It is carried out before March 29, 2027

---

## ⬜ Phase 8: Social features

Designed already, built after the rest of the system works. Ref: requirements §3.5. T8.1 to T8.4 need no AWS, so they can also be done after T7.5.

### ⬜ T8.1 Reactions: API

**Goal:** likes and dislikes in the API, with their totals.

**Depends on:** nothing pending; planned after Phase 7. **Enables:** T8.3.

**Includes:** the migration, both endpoints, the new fields of the video object and the events.

**Not included:** comments (T8.2) and the page (T8.3).

**Needs:** Docker, for the tests. No AWS. Cost: $0.

**Rules to respect:**
* Table and events: `docs/data-model.md` §2 and §6. A new migration: `V1__init.sql` is never edited
* Endpoints, fields and 404 on a video that is not public: `docs/api-contract.md` §7
* Lock order: `docs/limits-and-abuse.md` §3
* Lists must not run one query per video

**Steps:**
- [ ] **First step, with the user:** decide a limit
  * Problem: each change adds a row to `events`, and no document limits it. A script could fill the disk of the database
  * Recommendation: add an event only when the value really changes, and set a maximum of changes per user and hour
- [ ] Update `docs/limits-and-abuse.md`, and `docs/api-contract.md` if there is a new error code
- [ ] Add the migration, the endpoints and the fields

**Automatic tests:**
- [ ] Create, change, repeat and remove a reaction: totals, `myReaction` and events are right
- [ ] 401 without a session, 404 on a video that is not public (also for its owner), and the new limit
- [ ] Simultaneous reactions of one user leave one row
- [ ] A database that already has data accepts the migration

**Manual tests (user):**
- [ ] Start the local API with the database of the previous tasks: it starts, and the videos are still there

**Done when:**
- [ ] `./mvnw verify` passes

### ⬜ T8.2 Comments: API

**Goal:** publish, list and delete comments, with their limits.

**Depends on:** T8.1, only for the order of the migrations. **Enables:** T8.4.

**Includes:** the migration, the three endpoints and the limits.

**Not included:** editing or answering comments, which no document describes, and the page (T8.4).

**Needs:** Docker, for the tests. No AWS. Cost: $0.

**Rules to respect:**
* Table: `docs/data-model.md` §6. Endpoints and `Retry-After`: `docs/api-contract.md` §7
* Limits and how to check them: `docs/limits-and-abuse.md` §7. Values are configuration (§1), and the admin is exempt (§2)
* Deleted comments still count for the limit. The events never store the text

**Steps:**
- [ ] Add the migration and the configuration of the limits
- [ ] Add the endpoints, with the pagination of the other lists
- [ ] Add `COMMENT_RATE_LIMITED` with its header

**Automatic tests:**
- [ ] 1 and 1000 characters are accepted; blank and 1001 are rejected
- [ ] Both limits, their `Retry-After`, and two simultaneous comments: only one is accepted
- [ ] The author and the admin can delete; another user gets 403
- [ ] 404 on a video that is not public, also for its owner

**Manual tests (user):**
- [ ] Start the local API and open `/api/videos/<id>/comments` of a public video: an empty list

**Done when:**
- [ ] `./mvnw verify` passes

### ⬜ T8.3 Reactions: page

**Goal:** like and dislike buttons with their totals on the watch page.

**Depends on:** T6.5 and T8.1. **Enables:** T8.5.

**Includes:** the buttons, the totals and the sign-in when there is no session.

**Not included:** comments (T8.4) and a list of liked videos.

**Needs:** the local API and database. No AWS. Cost: $0.

**Rules to respect:**
* Page: `docs/frontend-spec.md` §7. Hidden on a video that is not public
* The buttons say their state to a screen reader: `docs/frontend-spec.md` §5
* If the request fails, the button and the total go back

**Steps:**
- [ ] Add the buttons and the totals
- [ ] Add the sign-in, and the error of the limit of T8.1

**Automatic tests:**
- [ ] Like, change to dislike and remove, with the right totals
- [ ] A failed request goes back; without a session, it opens the sign-in

**Manual tests (user):**
- [ ] Like a video and reload: it is still marked, and the total is right
- [ ] In a private window you see the totals, and the button asks you to sign in

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T8.4 Comments: page

**Goal:** read, write and delete comments below the description.

**Depends on:** T6.5 and T8.2. **Enables:** T8.5.

**Includes:** the form, the list with "Cargar más" and the delete button.

**Not included:** editing, answers and notifications.

**Needs:** the local API and database. No AWS. Cost: $0.

**Rules to respect:**
* Page, and who sees "Eliminar": `docs/frontend-spec.md` §7. Hidden on a video that is not public
* Comments are always shown as text, never as HTML: `docs/api-contract.md` §7
* An error never erases what the user wrote

**Steps:**
- [ ] Add the list with its loading, empty and error states
- [ ] Add the form, with the seconds left when the limit is reached
- [ ] Add the delete button, with confirmation

**Automatic tests:**
- [ ] A comment with HTML tags is shown as text
- [ ] The author sees the button on their own comments, the admin on all, and a visitor on none
- [ ] `COMMENT_RATE_LIMITED` shows the seconds and keeps the text

**Manual tests (user):**
- [ ] With a normal account, comment twice in a row: the second one shows the seconds left
- [ ] With the admin account, delete that comment

**Done when:**
- [ ] `npm test` and `npm run build` pass, and the manual tests give the expected result

### ⬜ T8.5 Deploy and check Phase 8

**Goal:** publish Phase 8 and check it on AWS.

**Depends on:** T8.1 to T8.4, T7.1, T7.1b, and T7.5 if AWS stays in use. **Enables:** the end of the project.

**Includes:** the new API image, its migrations and the new site.

**Not included:** infrastructure changes: Phase 8 needs none.

**Needs:** AWS, with the API and the database on. About $0.10.

**Rules to respect:**
* The API applies the migrations when it starts, and they are not undone by going back to the previous image
* API first, site last, so the page never calls endpoints that do not exist

**Steps:**
- [ ] **User:** if the data matters, take a snapshot of the database, which is billed until you delete it
- [ ] **User:** deploy the API and switch it on. Expected in the logs: the new migrations, without errors
- [ ] **User:** publish the site
- [ ] Update `README.md`

**Automatic tests:**
- [ ] Every test of `backend/` and `frontend/` passes on `main`

**Manual tests (user),** on the CloudFront address:
- [ ] Like and comment with a normal account, and delete the comment with the admin one
- [ ] The videos, users and views from before are still there
- [ ] Switch the API and the database off, and delete the snapshot when it is not needed

**Done when:**
- [ ] The manual tests give the expected result
- [ ] The API and the database are off

---

## Later

Ideas outside the phases. Decide them with the user before starting.

### ⬜ L.1 Export for the recommender

**Goal:** a file with the history of views, likes and comments, without personal data, to train a future recommender.

**Depends on:** T8.1 and T8.2 for likes and comments. **Enables:** a recommender, which is another project.

**Includes:** the decision of its mechanism, and the export.

**Not included:** the recommender.

**Needs:** unknown until the first step. The recommendation needs no AWS: $0.

**Rules to respect:**
* What it contains and what it must leave out: `docs/data-model.md` §7
* The file is never committed, and the key of the hash is a secret

**Steps:**
- [ ] **First step, with the user:** decide how it runs, its format and where the key lives
  * Recommendation: a script that runs by hand against the local database and writes a CSV. The database of AWS is private, so exporting from it needs its own design
- [ ] Update `docs/data-model.md` §7 with the decision
- [ ] Complete these steps and tests before writing code

**Automatic tests:**
- [ ] No name, avatar, Firebase UID, original user id or comment text appears in the file
- [ ] The same user always has the same hash with the same key

**Manual tests (user):**
- [ ] Export the local data and open the file: only the fields of `docs/data-model.md` §7 appear

**Done when:**
- [ ] The mechanism is documented and the tests pass
