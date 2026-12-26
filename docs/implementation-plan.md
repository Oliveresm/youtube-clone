# Implementation Plan: Cloud-Native YouTube Clone

This file only orders the work. Rules are in `AGENTS.md`, design in `docs/architecture.md` (arch), requirements in `docs/requirements.md`. A task is done only when its **Done when** criteria are verified with real command output.

**Variables:** a task that adds, changes or removes a variable is not done until `docs/setup.md` and the matching example file are updated in that same task (`AGENTS.md`, "Configuration values"). The pending tasks that are expected to create variables repeat it.

## Completed work
* Repository, `.gitignore`, `AGENTS.md`, `CLAUDE.md` and the design documents are committed.
* Spikes 1 to 5 were run and destroyed; their findings are already merged into the architecture document. The code stays in `spikes/` as reference. One path was not verified: the CloudWatch alarm → SNS email (acceptance check 7).

---

## Phase 1: Bootstrap stack (applied manually, once): DONE
Prerequisites (user): the email address for budget alerts.

**T1.1 State bucket: DONE.** In `infra/bootstrap`, manage the existing state bucket with the settings in arch §2, as the resource `aws_s3_bucket.state`, with `lifecycle { prevent_destroy = true }`. The bucket was created by hand, is empty, and is named `youtube-clone-<account-id>`: build the name from `aws_caller_identity` (no hardcoded account id). The user adopts it into the stack's state with `tofu import aws_s3_bucket.state <bucket-name>` before the plan; the agent does not run the import.
*Done when:* after the import, `tofu plan` shows only in-place updates or creations for versioning, Block Public Access, SSE-S3 and the TLS-only policy, and no destroy or replacement of the bucket.

**T1.2 AWS Budget: DONE.** The budget `youtube-clone-budget` ($30 monthly) already exists, created by hand in the console. Adopt it instead of creating another: manage it as `aws_budgets_budget.monthly` with the limit and notifications from arch §2. The user imports it first with `tofu import aws_budgets_budget.monthly <account-id>:youtube-clone-budget`; the agent does not run the import. The email is the variable `budget_email` (`docs/setup.md` §5).
*Done when:* after the import, `tofu plan` shows no destroy or replacement of the budget, and any in-place update only aligns it with arch §2 (three notifications, the user's email as subscriber).

**T1.3 GitHub OIDC provider and CI roles: DONE.** In `infra/bootstrap`, as decided in arch §7 (names, trust policies, permissions, boundary). The agent first proposes the design in Plan mode; the user reviews it before any code is written. The GitHub OIDC provider already exists in the account (`arn:aws:iam::<account-id>:oidc-provider/token.actions.githubusercontent.com`; there can be only one per URL): adopt it as `aws_iam_openid_connect_provider.github` instead of creating it. The user imports it before the plan (`tofu import aws_iam_openid_connect_provider.github <arn>`); the agent does not run the import. Before that, the user checks its client IDs and which existing roles trust it, so adopting it cannot break anything else.
*Done when:* after the user applies, `aws iam get-role` shows both trust policies with the exact `aud` and `sub`, and the boundary is attached to `youtube-clone-infra`.

**T1.4 GitHub Environment and OIDC test: DONE.** The user creates the `infra` environment in GitHub with required reviewers. The agent adds a test workflow `.github/workflows/oidc-test.yml` that assumes `youtube-clone-app-deploy` from `main`, and `youtube-clone-infra` from the `infra` environment (after approval), and only prints `aws sts get-caller-identity`. Role ARNs are built from the repository secret `AWS_ACCOUNT_ID` (not hardcoded), and the job needs `permissions: id-token: write`. Note: GitHub's `sub` claim carries the numeric IDs of the owner and the repo (see arch §7), and the account id is read from the secret `AWS_ACCOUNT_ID`.
*Done when:* both roles are assumed from the right context, the approval pause appears for `infra`, and assuming either role from another branch is denied.

**T1.5 Bootstrap state location: DONE.** Migrate the bootstrap state to the bucket (arch §7) with `tofu init -migrate-state`. Note: the bootstrap state now lives in the state bucket under the key `bootstrap/terraform.tfstate`, with `use_lockfile`. The bucket name is not in the code: it is passed on every `tofu init` (`docs/setup.md` §4). The backend of the `main` stack is configured in T4.1.
*Done when:* the bootstrap stack initializes against the bucket and no `terraform.tfstate` remains in `infra/bootstrap`.

---

## Phase 2: Define backend, data and frontend specs: DONE
A design session with the user before any backend or frontend code. Output goes to `docs/`, and the "Not yet defined" section of `AGENTS.md` is updated. No code and no infrastructure in this phase.

### Deliverables (in this order)
**D6** `docs/limits-and-abuse.md`
- [x] Upload slots per account and when a slot is released.
- [x] Global minute brake: reservation at signing, settlement in each outcome, daily and monthly reset.
- [x] 429 response and its message.
- [x] Admin exemption by Firebase UID (where the config lives, never committed).
- [x] `uploads_enabled` switch and per-user `can_upload` flag: where they live and who changes them.
- [x] Comment limits.
- [x] Concurrency: how simultaneous requests cannot exceed slots or minutes.

**D2** `docs/data-model.md`
- [x] Tables: users (including `can_upload`), videos (state columns, title, description, thumbnail, view count), upload slots, minute reservations and counters.
- [x] Timestamped event table(s) for views, likes and comments.
- [x] Phase 8 tables: likes/dislikes and comments (designed here, built in Phase 8).
- [x] Indexes and constraints.
- [x] Migrations approach.

**D1** `docs/api-contract.md`
- [x] Endpoints, request/response shapes and error format (including the 429).
- [x] Auth behavior: public endpoints (watch, list) and authenticated ones.
- [x] Upload flow (presigned POST), confirming the 15 min / 1 GB limits.
- [x] Status values.
- [x] Phase 8 endpoints: likes/dislikes and comments (designed here, built in Phase 8).

**D5** `docs/worker-contract.md`
- [x] Worker input (message format) and output (HLS 360p/720p, thumbnail, paths in S3).
- [x] ffprobe validation and what the worker reports in each outcome (rejected, failed, succeeded, real duration).
- [x] Retries: 3 attempts, then DLQ.
- [x] **Open question:** if the Lambda calls RunTask and returns successfully, SQS deletes the message, so a later Spot interruption is not retried on its own. D5 must define who detects the dead task, who relaunches it, and where the 3 attempts are counted. *Answered in `docs/worker-contract.md` §1.*
- [x] One conversion per video: repeated S3 events for the same `videoId` must not start more conversions (`docs/limits-and-abuse.md` §5.1).
- [x] Late uploads are ignored: objects that arrive after the signed upload deadline are not converted (§5.2).
- [x] Duration limit per video: the worker enforces the signed maximum duration (15 min, or 60 for the admin) without database access (§5.3).
- [x] Message types sent to the backend: `PROCESSING_STARTED`, `TRANSCODE_COMPLETE` and `TRANSCODE_ERROR` (the names already used in arch §5.1 and §6).
- [x] Confirm the output file names used in `docs/api-contract.md` §3: `videos/{videoId}/master.m3u8` and `videos/{videoId}/thumbnail.jpg`.

**D3** `docs/frontend-spec.md`
- [x] Pages and flows: public list and watch (no login), Google login, upload, own videos (edit, delete).
- [x] Components, and how the app calls the API.
- [x] Phase 8 UI (likes/dislikes, comments) marked as later.

**D4** Build tool and tests, recorded in `AGENTS.md`
- [x] Backend build tool (Maven or Gradle), test tooling and package structure.
- [x] Frontend and worker build and test commands.
- [x] Dispatcher and worker language: Python with `boto3` (`docs/worker-contract.md`).
- [x] Dispatcher and worker test tooling.

**D7** Update the owning documents (only after D1 to D6 are approved)
- [x] Arch §5 and §6: MediaConvert → Fargate Spot worker (`docs/worker-contract.md`); remove the MediaConvert EventBridge rules and the MediaConvert role; add ECR and the worker task definition. Add the `jobs` queue (visibility 5 min, `maxReceiveCount` 3) with its DLQ and DLQ alarm, next to the existing `status` queue. The dispatcher Lambda has two triggers: the S3 `ObjectCreated` event on `raw/` and an EventBridge schedule every 5 min. The dispatcher role and the worker task role get exactly the permissions of `docs/worker-contract.md` §7, nothing else (this replaces the Lambda IAM in arch §5.2 step 2).
- [x] Arch §8, presigned POST: it lasts 15 min (not "e.g. 5 minutes"), and its policy includes the `x-amz-meta-*` fields of `docs/limits-and-abuse.md` §5.
- [x] Arch §8, backend task role: add `s3:DeleteObject` on the processed bucket and `s3:ListBucket` on the processed bucket (to find the files of each video). The cleanup job does not look in S3, so the backend needs no read access to the raw bucket.
- [x] Arch §5.2 step 7 and §6: replace the 2-hour cron with the cleanup job of `docs/limits-and-abuse.md` §4.
- [x] Arch §5.1: remove `occurredAt`; the messages are the ones in `docs/worker-contract.md` §6.
- [x] Arch §5.2 step 5: `maxReceiveCount` 3 on the `jobs` queue; the `status` queue is written by the dispatcher and the worker through their IAM roles.
- [x] Arch §7: remove `mediaconvert` from the `iam:PassRole` list of the `infra` role. The 5 min schedule is an EventBridge rule, not EventBridge Scheduler.
- [x] Arch §9: remove MediaConvert and add the cost of the worker.
- [x] Requirements §1 and §3.3: remove MediaConvert and the email notification to the owner. The owner sees the failure on the page; the alert email goes only to the admin.
- [x] Requirements §3.3: replace "more than 2 hours" with a reference to `docs/limits-and-abuse.md` §4.
- [x] Requirements §4.1: clarify that "single task" refers to the API service.
- [x] Requirements, acceptance check 6: replace it with the tests of `docs/worker-contract.md` §8.
- [x] Arch §4, `frontend-hosting`: replace "Next.js static export" with the React + TypeScript + Vite single-page build of `docs/frontend-spec.md` §1. Remove the Next.js config line (`output: 'export'`, `trailingSlash: true`); the video page is `/watch?v=<id>` (no trailing slash).
- [x] Arch §4, CloudFront Function: replace the per-directory rewrite (append `index.html` to `/`, append `/index.html` to extensionless paths) with the rule of `docs/frontend-spec.md` §6: any path whose last segment has no file extension, `/` included, is rewritten to `/index.html`; paths with an extension are not rewritten.
- [x] Arch §4, development CORS: the local development origin is `http://localhost:5173` (the Vite default port, `docs/frontend-spec.md` §6), not `http://localhost:3000`, in both the `raw-videos` bucket CORS and the CloudFront Response Headers Policy.
- [x] Requirements §2, frontend: replace "Next.js (React), Tailwind CSS, TypeScript, static export" with React, TypeScript and Vite (single-page app), plain CSS with CSS Modules (`docs/frontend-spec.md` §1). The video route is `/watch?v=<id>`.
- [x] Requirements §3.4: the player is `hls.js` (drop "or `video.js`").
- [x] Requirements, acceptance check 3: `/watch/?v=<id>` becomes `/watch?v=<id>`.
- [x] Requirements: add moderation; remove the byte quota, the release of the reservation on `FAILED`, "duration is not enforced" and the 500 MB limit (replaced by upload slots and processed minutes).
- [x] Move the Phase 2 decisions into the documents that own them, and remove their list from this file.

*Done when:* the user approves D1 to D6, D7 is applied, and `AGENTS.md` has real commands instead of "TBD".

---

## Phase 3: Backend (local first): DONE
**T3.1 Skeleton: DONE.** Spring Boot, Spring Security, Flyway, `server.servlet.context-path=/api`, actuator health only. Versions: requirements §2. Local services in `backend/compose.yaml` (PostgreSQL and ElasticMQ, `AGENTS.md` D4). Configuration through the environment variables of arch §8.
Spring Cloud AWS is not added here (see T3.6).
*Done when:* the app starts locally with `backend/compose.yaml` and `/api/actuator/health` is UP.

**T3.2 JWT validation: DONE.** (arch §8)
*Done when:* tests reject wrong issuer, wrong audience and bad signature.

**T3.3 Data model, state machine and settlement: DONE.** (`docs/data-model.md` §3 and §4, `docs/limits-and-abuse.md` §4)
*Done when:* tests cover duplicate messages, out-of-order messages, `COMPLETE` after `FAILED`, no downgrade from `READY`, every row of the settlement table, and that simultaneous messages settle a video only once.

**T3.4 Upload endpoint with slots and minute reservation: DONE.** (`docs/limits-and-abuse.md` (D6), `docs/api-contract.md` §4, requirements §3.2; presigned POST per arch §8, reusing the approach validated in `spikes/spike2-java`).
**Deadlock warning:** check whether the account has another upload in progress **before** taking any lock (the order of `docs/limits-and-abuse.md` §2), and answer 409 `UPLOAD_IN_PROGRESS` if so. Check it again once the user is locked, because the other upload can appear in between (`docs/limits-and-abuse.md` §3). The reservation locks the user and the counters and then inserts the video. If it got that far while a settlement of the previous upload was open, the insert would wait on the unique index `videos_one_upload_per_owner` for the settlement, and the settlement would wait for the user or the counters.
*Done when:* tests show concurrent requests cannot exceed the upload slots or the minute brake, the slot is **not** released on `FAILED` and is released only if the upload never completed, and the reserved minutes are settled as in `docs/limits-and-abuse.md` §4. A test runs a reservation and a settlement of the same user at the same time and shows that neither ends in a deadlock and the slots and counters stay correct. Tests decode the signed POST policy and check every condition of arch §8, including the exact values of the `x-amz-meta-*` fields (upload deadline and maximum duration, D6 §5). These tests use the fixed fake credentials of the `local` profile, never real ones. That S3 really rejects a POST that omits or changes those fields is verified in T4.5, after T4.4.

**T3.5 User and video endpoints: DONE.** (`docs/api-contract.md` §2, §3 and §5): `GET /me`, `GET /me/videos`, `GET /videos`, `GET /videos/{id}`, `PATCH /videos/{id}`, `DELETE /videos/{id}` and `POST /videos/{id}/views`.
*Done when:* tests show ownership enforced by user id, the visibility rules of `docs/api-contract.md` §3 (404 for a video the caller cannot see, 403 when changing someone else's public video), the creation and update of the user of `docs/data-model.md` §5, the 409 `VIDEO_NOT_FINISHED` on delete, and views counted at most once per user and video every 30 min.

**T3.5b Admin endpoints: DONE.** (`docs/api-contract.md` §2 and §6, `docs/limits-and-abuse.md` §2 and §6): `GET /admin/videos`, `PUT /admin/videos/{id}/moderation`, `PUT /admin/users/{id}/can-upload`, `GET /admin/settings` and `PUT /admin/settings`. The admin list comes from `ADMIN_FIREBASE_UIDS` (arch §8).
*Done when:* tests show that every `/admin/*` endpoint returns 401 `UNAUTHENTICATED` without a token and 403 `FORBIDDEN` to a caller whose UID is not in the list; the moderation queue filters by status, lists only `READY` videos oldest first and carries `ownerCanUpload`; approving a rejected video returns 409 `MODERATION_FINAL` and moderating a video that is not `READY` returns 409 `VIDEO_NOT_READY`; rejecting deletes the converted files (through the S3 test double) and does not return the slot; `canUpload = false` makes `POST /videos` return 403 `UPLOAD_NOT_ALLOWED`; and `uploadsEnabled = false` makes it return 503 `UPLOADS_DISABLED` for everyone except the admin.

**T3.6 Status consumer and cleanup job: DONE.** (arch §5.2 steps 5 and 6, `docs/worker-contract.md` §6, `docs/limits-and-abuse.md` §4).
**First step:** check in the official documentation whether Spring Cloud AWS 4.3.x has a final release and is compatible with Spring Boot 4.2.x and Java 17. If so, use it. If not, use the AWS SDK for Java v2 directly (`SqsClient` with long polling). Do not use pre-release versions.
*Done when:* the result of the check is reported, and tests against ElasticMQ confirm idempotency and the conditional behavior, and that a `TRANSCODE_COMPLETE` of a deleted or rejected video deletes its converted files again, even if the message is repeated and does not change the state (`docs/worker-contract.md` §6).

**T3.7 Container image: DONE.** (arch §3 health check).
*Done when:* the image builds, runs locally and its health check passes.

---

## Phase 4: Infrastructure (`infra/main`): IN PROGRESS
Build modules incrementally; the user applies and verifies each one. Details are in the architecture sections shown.

The cost decisions are in arch §1, §3 and §9.

**Order:** T4.3, T4.5, T4.4, T4.6, T4.7. The API does not start without the names of the two video buckets and the URL of the `status` queue, so T4.5 creates them before the API is switched on for the first time. T4.3 already fixes their names, in `infra/main/compute.tf`.

**Pending (from Phase 2):**
* Choose the metric of the RDS CPU alarm (arch §3): decided in T4.7.
* Decide whether to stop RDS in months without use (arch §9).
  * RDS and the ECS service are stopped and started together: set the desired count to 0 before stopping RDS, and wait until RDS is available before setting it back to 1. Take into account that AWS starts a stopped RDS instance again by itself after 7 days.
* Recommender export (`docs/data-model.md` §7): define the export mechanism, with anonymization.

**T4.0 Bootstrap: `iam:PassRole` of the `infra` role: DONE.** In `infra/bootstrap/ci_roles.tf`, remove `mediaconvert.amazonaws.com` from the `iam:PassedToService` values of the `iam:PassRole` statement, and confirm that `ecs-tasks.amazonaws.com` and `lambda.amazonaws.com` stay allowed (arch §7). The user runs `tofu plan` and `tofu apply`.
*Done when:* the plan shows only an in-place update of the `infra` role's inline IAM policy, and after the apply that policy allows `iam:PassRole` only to `ecs-tasks.amazonaws.com` and `lambda.amazonaws.com`.

**T4.1 Network and `main` backend: DONE.** (arch §3; backend per arch §7). Configure the S3 backend of `infra/main` in the state bucket with the key `main/terraform.tfstate` and `use_lockfile`, with the bucket passed through `-backend-config` as in `infra/bootstrap`. It includes the security groups of the VPC Link, the API and the database; the worker one belongs to T5.2.
*Done when:* `tofu init` in `infra/main` initializes against the bucket, and `tofu plan` shows the network of arch §3.
**T4.2 Data: DONE.** (arch §3 database; generated password to SSM SecureString, arch §7).
**T4.3 Compute: DONE.** (arch §3 and §8: ECR, cluster, Spot service, execution role and task role, health check, log retention). OpenTofu creates the service with desired count 0. Verified on ECS with the image `2c75179`: the task reached `HEALTHY`, Flyway applied V1 on RDS, and the API started in 38 s.
*Done when:* the API starts on ECS and its health check passes.
**T4.4 Ingress: DONE.** (arch §3: Cloud Map, VPC Link, HTTP API routes and throttling). After T4.5. It adds no variables. Verified through the public URL: health and the public video list answer 200, and `/api/me` without a session answers 401.
**T4.5 Storage and `status` queue: DONE.** (arch §4: `raw-videos` and `processed-videos`, raw CORS and lifecycle; T4.6 creates `frontend-hosting`; arch §5.1 and §5.2 step 4: the `status` queue and its DLQ, without the alarm). The raw CORS starts with the local development origin only; T4.6 adds the CloudFront domain. It adds no variables.
Verified with `spikes/upload-check` against the real raw bucket: S3 rejected a POST with either `x-amz-meta-*` field changed or omitted, with another key and with an empty file, and accepted the original one. The file arrived with its size and metadata.
*Done when* (checked after T4.4)*:* against the real raw bucket, a POST signed by the backend succeeds, and S3 rejects a POST that omits or changes any `x-amz-meta-*` field (`docs/limits-and-abuse.md` §5).
**T4.6 CDN** (arch §4: the `frontend-hosting` bucket, OAC, bucket policies, behaviors, Function, and the CloudFront domain in the raw CORS). If it creates or changes variables, register them in `docs/setup.md`.
**T4.7 Alerts** (arch §5.3: `alerts` SNS topic with `alert_email` variable, and the RDS CPU alarm of arch §3, which notifies it). **First step:** choose the alarm metric with the user: CPU usage or surplus credits. Register `alert_email` in `docs/setup.md` and in `infra/main/terraform.tfvars.example`.
*Done when (phase):* `tofu apply` works from the CI `infra` role with approval, and the deployed backend answers through CloudFront at `/api/...`.

---

## Phase 5: Transcoding pipeline: TODO
**Pending (from Phase 2):**
* Spike 6, **before** building the worker: FFmpeg on Fargate Spot with a real 15-minute video. It must answer what `docs/worker-contract.md` §8 asks: conversion time and memory with 2 and 4 vCPU, real cost, output size, and whether acceptance test 5 works (stopping the task mid-conversion leads to a second attempt that ends `READY`). Its results set the final worker task size (§7) and confirm or change the conversion timeout (§3).
* Verify the CloudWatch alarm → SNS email path.

**T5.1 Dispatcher Lambda** (`docs/worker-contract.md` §2, and its role in §7; arch §5.2 step 2). Python, tests with pytest. Its asynchronous invocation has the `alerts` topic as OnFailure destination; there is no CloudWatch alarm for its failures. Register the variables of the dispatcher in `docs/setup.md`.
**T5.2 Worker** (`docs/worker-contract.md` §3 to §5, and its resources and role in §7; arch §5.2 step 3). FFmpeg container with the `base`, `test` and `final` Dockerfile stages of `AGENTS.md`, its ECR repository, the Fargate Spot task definition, the execution and task roles, and the worker security group. Register the variables of the worker in `docs/setup.md`.
*Done when:* `docker run --rm youtube-clone-worker-test` passes with a normal, a vertical, a silent, a too long and a corrupt file.
**T5.3 `jobs` queue and DLQ alarms** (arch §5.1, §5.2 step 4, §5.3): `jobs` with its DLQ, and the alarms of both DLQs. T4.5 creates `status` and its DLQ. If it creates or changes variables, register them in `docs/setup.md`.
**T5.4 Dispatcher triggers** (arch §5.2 step 1): the S3 event notification on `raw/` and the EventBridge rule `rate(5 minutes)`, both targeting the dispatcher Lambda.
*Done when (phase):* the acceptance tests of `docs/worker-contract.md` §8 pass on AWS.

---

## Phase 6: Frontend: TODO
Depends on `docs/frontend-spec.md` (D3).
**T6.1 Skeleton.** React, TypeScript and Vite single-page app, plain CSS with CSS Modules (`docs/frontend-spec.md` §1). `.gitignore` already covers Vite (`dist/`, `*.local`, `coverage/`). Create `frontend/.env.example` and register `DEV_SITE_ORIGIN` and every `VITE_*` variable in it and in `docs/setup.md`.
**T6.2 Auth.** Firebase login and token attached to API calls. (User: add the CloudFront domain to Firebase authorized domains.) Register the Firebase web configuration in `docs/setup.md` and `frontend/.env.example`, and add the authorized domain to the steps of `docs/setup.md`.
**T6.3 Upload flow.** Request upload, POST to S3, show status updates.
**T6.4 Library and player.** Video list, metadata editing, `/watch?v=<id>` with hls.js.
*Done when:* the full flow works in the browser through CloudFront: log in, upload, wait for `READY`, play.

---

## Phase 7: CI/CD and hardening: TODO
**T7.1 App deploy workflow** (build and push the API image, update ECS service, sync frontend, invalidate CloudFront; also build and push the worker image and update the dispatcher Lambda code; `app-deploy` role). The permissions for the worker image and the dispatcher code are decided in this task. Register every GitHub secret or variable it needs in `docs/setup.md`.
**T7.2 Infra workflow** (plan on pull request, apply after approval; `infra` role and environment). Register every GitHub secret or variable it needs in `docs/setup.md`, including how the workflow receives the values of `terraform.tfvars`, which are not in git.
*Open:* the `infra` role trusts only the `infra` environment (arch §7), and that environment accepts only the `main` branch. A job running for a pull request cannot enter it, so it cannot assume the role as configured, and this task must first decide, with the user, how the plan runs on a pull request.
**T7.3 Destroy test.** `tofu destroy` of `main` from a clean deployment.
*Done when:* destroy completes without manual cleanup and the bootstrap stack is intact; repeat after major infra changes.

**T7.4 Final acceptance checks.** Run the acceptance checks in the requirements document.

---

## Phase 8: Social features: TODO
Likes, dislikes and comments (requirements §3.5). Their tables and endpoints are designed in `docs/data-model.md` §6 and `docs/api-contract.md` §7, the UI in `docs/frontend-spec.md` §7; they are built here, after the rest of the system works. Comment limits come from `docs/limits-and-abuse.md` §7.
