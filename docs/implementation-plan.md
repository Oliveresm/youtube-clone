# Implementation Plan: Cloud-Native YouTube Clone

This file only orders the work. Rules are in `AGENTS.md`, design in `docs/architecture.md` (arch), requirements in `docs/requirements.md`. A task is done only when its **Done when** criteria are verified with real command output.

## Completed work
* Repository, `.gitignore`, `AGENTS.md`, `CLAUDE.md` and the design documents are committed.
* Spikes 1 to 5 were run and destroyed; their findings are already merged into the architecture document. The code stays in `spikes/` as reference. One path was not verified: the CloudWatch alarm → SNS email (acceptance check 7).

---

## Phase 1: Bootstrap stack (applied manually, once): DONE
Prerequisites (user): the email address for budget alerts.

**T1.1 State bucket: DONE.** In `infra/bootstrap`, manage the existing state bucket with the settings in arch §2, as the resource `aws_s3_bucket.state`, with `lifecycle { prevent_destroy = true }`. The bucket was created by hand, is empty, and is named `youtube-clone-<account-id>`: build the name from `aws_caller_identity` (no hardcoded account id). The user adopts it into the stack's state with `tofu import aws_s3_bucket.state <bucket-name>` before the plan; the agent does not run the import.
*Done when:* after the import, `tofu plan` shows only in-place updates or creations for versioning, Block Public Access, SSE-S3 and the TLS-only policy, and no destroy or replacement of the bucket.

**T1.2 AWS Budget: DONE.** The budget `youtube-clone-budget` ($30 monthly) already exists, created by hand in the console. Adopt it instead of creating another: manage it as `aws_budgets_budget.monthly` with the limit and notifications from arch §2. The user imports it first with `tofu import aws_budgets_budget.monthly <account-id>:youtube-clone-budget`; the agent does not run the import. The email is the variable `budget_email` (no default), set in a non-committed `terraform.tfvars`; provide `terraform.tfvars.example`.
*Done when:* after the import, `tofu plan` shows no destroy or replacement of the budget, and any in-place update only aligns it with arch §2 (three notifications, the user's email as subscriber).

**T1.3 GitHub OIDC provider and CI roles: DONE.** In `infra/bootstrap`, as decided in arch §7 (names, trust policies, permissions, boundary). The agent first proposes the design in Plan mode; the user reviews it before any code is written. The GitHub OIDC provider already exists in the account (`arn:aws:iam::<account-id>:oidc-provider/token.actions.githubusercontent.com`; there can be only one per URL): adopt it as `aws_iam_openid_connect_provider.github` instead of creating it. The user imports it before the plan (`tofu import aws_iam_openid_connect_provider.github <arn>`); the agent does not run the import. Before that, the user checks its client IDs and which existing roles trust it, so adopting it cannot break anything else.
*Done when:* after the user applies, `aws iam get-role` shows both trust policies with the exact `aud` and `sub`, and the boundary is attached to `youtube-clone-infra`.

**T1.4 GitHub Environment and OIDC test: DONE.** The user creates the `infra` environment in GitHub with required reviewers. The agent adds a test workflow `.github/workflows/oidc-test.yml` that assumes `youtube-clone-app-deploy` from `main`, and `youtube-clone-infra` from the `infra` environment (after approval), and only prints `aws sts get-caller-identity`. Role ARNs are built from the repository secret `AWS_ACCOUNT_ID` (not hardcoded), and the job needs `permissions: id-token: write`. Note: GitHub's `sub` claim carries the numeric IDs of the owner and the repo (see arch §7), and the account id is read from the secret `AWS_ACCOUNT_ID`.
*Done when:* both roles are assumed from the right context, the approval pause appears for `infra`, and assuming either role from another branch is denied.

**T1.5 Bootstrap state location: DONE.** Migrate the bootstrap state to the bucket (arch §7) with `tofu init -migrate-state`. The `main` stack is configured against the same bucket. Note: the bootstrap state now lives in the state bucket under the key `bootstrap/terraform.tfstate`, with `use_lockfile`. The bucket name is not in the code: pass it with `-backend-config="bucket=<name>"` on every `tofu init` in `infra/bootstrap`.
*Done when:* both stacks initialize against the bucket and no `terraform.tfstate` remains in the working tree.

---

## Phase 2: Define backend, data and frontend specs: TODO
A design session with the user before any backend or frontend code. Output goes to `docs/`, and the "Not yet defined" section of `AGENTS.md` is updated. No code and no infrastructure in this phase.

### Decisions taken
These decisions are recorded here until D7 moves them into the documents that own them. Until then, where the architecture or requirements documents disagree with this list, this list is the latest decision.

1. **Transcoder.** FFmpeg on Fargate Spot, one worker task at a time, which processes queued videos one by one and exits when the queue is empty (replaces MediaConvert). Output: HLS 360p and 720p, plus a thumbnail. Maximum file size 1 GB, enforced by S3 with `content-length-range` in the presigned POST. Maximum duration 15 min, validated with ffprobe, which also checks that the file is a valid video; reject the video if either check fails. Retries through SQS: 3 attempts, then DLQ.
2. **Limits.**
   * Upload slots: 3 uploads per account, for the account's lifetime. Deleting a video does not return the slot. The slot is released only if the upload never completed; it is **not** released if the conversion fails (whether ffprobe rejects it or the conversion fails later).
   * Global brake on processed minutes: 120 per day and 600 per month. 15 min are reserved when the upload permission is signed. Settlement:
     * ffprobe rejects the video before converting: the 15 min are returned.
     * The conversion fails while running: nothing is returned (the compute was spent).
     * The conversion succeeds: the difference between 15 min and the real duration is returned.
   * When a check fails, the status and error code are the ones in the table of `docs/limits-and-abuse.md` §2 (not always 429; for example 503 `UPLOADS_DISABLED`, 409 `UPLOAD_IN_PROGRESS`, 429 `DEMO_LIMIT_REACHED`).
   * Admin account: identified by its Firebase UID in non-versioned configuration. Its exemptions and the technical ceilings that still apply to it are in `docs/limits-and-abuse.md` §2.
   * Global switch `uploads_enabled`.
3. **Login.** Google only, with a verified email. Per-user flag `can_upload`.
4. **Product.** Watching videos needs no login. A video from another user (non-admin account) is public only when it is `READY` and approved by the admin. Owners can delete their videos and edit their title and description. The admin can delete any video. Thumbnail in the video list. View counter. Likes/dislikes and comments need an account (comment limits defined in D6). Likes, dislikes and comments are designed in D2 and D1 but built last, in Phase 8.
5. **Region.** Stays `us-east-1`.
6. **Future recommender** (trained on the user's PC). Store timestamped events (views, likes, comments). Anonymize them on export; the export mechanism is a note for Phase 4.

### Deliverables (in this order)
**D6** `docs/limits-and-abuse.md`
- [x] Upload slots per account and when a slot is released (decision 2).
- [x] Global minute brake: reservation at signing, settlement in each outcome, daily and monthly reset.
- [x] 429 response and its message.
- [x] Admin exemption by Firebase UID (where the config lives, never committed).
- [x] `uploads_enabled` switch and per-user `can_upload` flag: where they live and who changes them.
- [x] Comment limits.
- [x] Concurrency: how simultaneous requests cannot exceed slots or minutes.

**D2** `docs/data-model.md`
- [x] Tables: users (including `can_upload`), videos (state columns, title, description, thumbnail, view count), upload slots, minute reservations and counters.
- [x] Timestamped event table(s) for views, likes and comments (decision 6).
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
- [ ] Arch §5 and §6: MediaConvert → Fargate Spot worker (`docs/worker-contract.md`); remove the MediaConvert EventBridge rules and the MediaConvert role; add ECR and the worker task definition. Add the `jobs` queue (visibility 5 min, `maxReceiveCount` 3) with its DLQ and DLQ alarm, next to the existing `status` queue. The dispatcher Lambda has two triggers: the S3 `ObjectCreated` event on `raw/` and an EventBridge schedule every 5 min. The dispatcher role and the worker task role get exactly the permissions of `docs/worker-contract.md` §7, nothing else (this replaces the Lambda IAM in arch §5.2 step 2).
- [ ] Arch §8, presigned POST: it lasts 15 min (not "e.g. 5 minutes"), and its policy includes the `x-amz-meta-*` fields of `docs/limits-and-abuse.md` §5.
- [ ] Arch §8, backend task role: add `s3:DeleteObject` on the processed bucket and `s3:ListBucket` on the processed bucket (to find the files of each video). The cleanup job does not look in S3, so the backend needs no read access to the raw bucket.
- [ ] Arch §5.2 step 7 and §6: replace the 2-hour cron with the cleanup job of `docs/limits-and-abuse.md` §4.
- [ ] Arch §5.1: remove `occurredAt`; the messages are the ones in `docs/worker-contract.md` §6.
- [ ] Arch §5.2 step 5: `maxReceiveCount` 3 on the `jobs` queue; the `status` queue is written by the dispatcher and the worker through their IAM roles.
- [ ] Arch §7: remove `mediaconvert` from the `iam:PassRole` list of the `infra` role. The 5 min schedule is an EventBridge rule, not EventBridge Scheduler.
- [ ] Arch §9: remove MediaConvert and add the cost of the worker.
- [ ] Requirements §1 and §3.3: remove MediaConvert and the email notification to the owner. The owner sees the failure on the page; the alert email goes only to the admin.
- [ ] Requirements §3.3: replace "more than 2 hours" with a reference to `docs/limits-and-abuse.md` §4.
- [ ] Requirements §4.1: clarify that "single task" refers to the API service.
- [ ] Requirements, acceptance check 6: replace it with the tests of `docs/worker-contract.md` §8.
- [ ] Arch §4, `frontend-hosting`: replace "Next.js static export" with the React + TypeScript + Vite single-page build of `docs/frontend-spec.md` §1. Remove the Next.js config line (`output: 'export'`, `trailingSlash: true`); the video page is `/watch?v=<id>` (no trailing slash).
- [ ] Arch §4, CloudFront Function: replace the per-directory rewrite (append `index.html` to `/`, append `/index.html` to extensionless paths) with the rule of `docs/frontend-spec.md` §6: any path whose last segment has no file extension, `/` included, is rewritten to `/index.html`; paths with an extension are not rewritten.
- [ ] Arch §4, development CORS: the local development origin is `http://localhost:5173` (the Vite default port, `docs/frontend-spec.md` §6), not `http://localhost:3000`, in both the `raw-videos` bucket CORS and the CloudFront Response Headers Policy.
- [ ] Requirements §2, frontend: replace "Next.js (React), Tailwind CSS, TypeScript, static export" with React, TypeScript and Vite (single-page app), plain CSS with CSS Modules (`docs/frontend-spec.md` §1). The video route is `/watch?v=<id>`.
- [ ] Requirements §3.4: the player is `hls.js` (drop "or `video.js`").
- [ ] Requirements, acceptance check 3: `/watch/?v=<id>` becomes `/watch?v=<id>`.
- [ ] Requirements: add moderation; remove the byte quota, the release of the reservation on `FAILED`, "duration is not enforced" and the 500 MB limit (replaced by upload slots and processed minutes).
- [ ] Move the "Decisions taken" above into the documents that own them, and remove that list from this file.

*Done when:* the user approves D1 to D6, D7 is applied, and `AGENTS.md` has real commands instead of "TBD".

---

## Phase 3: Backend (local first): TODO
**T3.1 Skeleton.** Spring Boot, Spring Security, Flyway, PostgreSQL via Docker Compose, `server.servlet.context-path=/api`, actuator health only.
*Done when:* the app starts locally and `/api/actuator/health` is UP.

**T3.2 JWT validation** (arch §8).
*Done when:* tests reject wrong issuer, wrong audience and bad signature.

**T3.3 Data model and state machine** (arch §6).
*Done when:* tests cover duplicate messages, out-of-order messages, `COMPLETE` after `FAILED`, and no downgrade from `READY`.

**T3.4 Upload endpoint with quota** (`docs/limits-and-abuse.md` (D6), requirements §3.2 after D7; presigned POST per arch §8, reusing the approach validated in `spikes/spike2-java`).
*Done when:* tests show concurrent requests cannot exceed the upload slots or the minute brake, the slot is **not** released on `FAILED` and is released only if the upload never completed, and the reserved minutes are settled as in Phase 2 decision 2. The signed `x-amz-meta-*` fields of the POST policy (upload deadline and maximum duration, D6 §5) are validated: S3 rejects a POST that omits or changes them.

**T3.5 Metadata endpoints.** Create/update title and description, list videos, get video with status and playback URL.
*Done when:* ownership is enforced by user id, with tests.

**T3.6 SQS consumer and cron** (arch §5.2 steps 6 and 7).
*Done when:* tests (LocalStack or equivalent) confirm idempotency and the conditional behavior.

**T3.7 Container image** (arch §3 health check).
*Done when:* the image builds, runs locally and its health check passes.

---

## Phase 4: Infrastructure (`infra/main`): TODO
Build modules incrementally; the user applies and verifies each one. Details are in the architecture sections shown.

**Cost notes (from Phase 2):**
* Estimated fixed cost ~$24-27/month: RDS ~$12 plus storage ~$2.3, Fargate Spot API ~$5-6, public IPv4 $3.65.
* RDS with public access disabled. RDS T4g runs in Unlimited CPU credit mode: add a CloudWatch alarm on RDS CPU usage or surplus credits (verify in this phase).
* Evaluate stopping/starting RDS in months without use.
* Do not create a NAT Gateway, ALB, Secrets Manager secrets or customer-managed KMS keys.
* Recommender export (Phase 2 decision 6): define the export mechanism, with anonymization, in this phase.

**T4.1 Network** (arch §3).
**T4.2 Data** (arch §3 database; generated password to SSM SecureString, arch §7).
**T4.3 Compute** (arch §3 and §8: ECR, cluster, Spot service, execution role and task role, health check, log retention).
**T4.4 Ingress** (arch §3: Cloud Map, VPC Link, HTTP API routes).
**T4.5 Storage** (arch §4: three buckets, raw CORS and lifecycle).
**T4.6 CDN** (arch §4: OAC, bucket policies, behaviors, Function).
**T4.7 Alerts** (arch §5.3: `alerts` SNS topic with `alert_email` variable).
*Done when (phase):* `tofu apply` works from the CI `infra` role with approval, and the deployed backend answers through CloudFront at `/api/...`.

---

## Phase 5: Transcoding pipeline: TODO
**Pending (from Phase 2):**
* Spike 6, **before** building the worker: FFmpeg on Fargate Spot with a real 15-minute video. It must answer what `docs/worker-contract.md` §8 asks: conversion time and memory with 2 and 4 vCPU, real cost, output size, and whether acceptance test 5 works (stopping the task mid-conversion leads to a second attempt that ends `READY`). Its results set the final worker task size (§7) and confirm or change the conversion timeout (§3).
* Prevent duplicate conversions from repeated S3 events.
* Verify the CloudWatch alarm → SNS email path.

**T5.1 Lambda dispatcher** (arch §5.2 step 2).
**T5.2 MediaConvert setup** (arch §5.2 step 3). *Note: to be rewritten after D7.*
**T5.3 SQS, DLQ and alarm** (arch §5.2 step 5, §5.3).
**T5.4 EventBridge rules** (arch §5.1 and §5.2 step 4). *Note: to be rewritten after D7.*
*Done when:* a short real video ends `READY` with playable segments, a corrupt file ends `FAILED`, duplicated S3 events create only one job, and a message that exhausts its receives lands in the DLQ **and the alert email arrives**.

---

## Phase 6: Frontend: TODO
Depends on `docs/frontend-spec.md` (D3).
**T6.1 Skeleton.** React, TypeScript and Vite single-page app, plain CSS with CSS Modules (`docs/frontend-spec.md` §1).
**T6.2 Auth.** Firebase login and token attached to API calls. (User: add the CloudFront domain to Firebase authorized domains.)
**T6.3 Upload flow.** Request upload, POST to S3, show status updates.
**T6.4 Library and player.** Video list, metadata editing, `/watch?v=<id>` with hls.js.
*Done when:* the full flow works in the browser through CloudFront: log in, upload, wait for `READY`, play.

---

## Phase 7: CI/CD and hardening: TODO
**T7.1 App deploy workflow** (build and push image, update ECS service, sync frontend, invalidate CloudFront; `app-deploy` role).
**T7.2 Infra workflow** (plan on pull request, apply after approval; `infra` role and environment).
**T7.3 Destroy test.** `tofu destroy` of `main` from a clean deployment.
*Done when:* destroy completes without manual cleanup and the bootstrap stack is intact; repeat after major infra changes.

**T7.4 Final acceptance checks.** Run the acceptance checks in the requirements document.

---

## Phase 8: Social features: TODO
Likes, dislikes and comments (Phase 2 decision 4). Their tables and endpoints are designed in D2 and D1; they are built here, after the rest of the system works. Comment limits come from D6.
