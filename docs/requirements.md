# Project Context and Requirements: Cost-Optimized Cloud-Native YouTube Clone (Revision 4)

This document says **what** the system must do and how it is accepted. **How** it is built on AWS (resources, policies, roles, queues, alerts) lives in `docs/architecture.md`; this document only refers to it by section ("arch §N") and does not repeat it. Product limits, the data model, the HTTP contract, the video pipeline and the frontend each have their own document in `docs/`, linked below.

## 1. System Context
**Note for AI Assistant/Reviewers:** This document describes a portfolio project that showcases event-driven cloud architecture, backend resilience and modern IaC practices. Because it uses a 24/7 container and a relational database, it is defined as a **Cost-Optimized Cloud-Native Architecture** (~$25-$30/month, excluding the usage of the video worker), not strictly "serverless".

The application is a video streaming platform using adaptive bitrate streaming (HLS). It prioritizes operational controls, abuse prevention and infrastructure lifecycle management over happy-path implementations.

## 2. Technology Stack
* **Frontend:** React, TypeScript and Vite (single-page application), plain CSS with CSS Modules (`docs/frontend-spec.md` §1). The video route uses a query parameter (`/watch?v=<id>`); no dynamic route segments.
* **Backend:** Java 17, Spring Boot 4.2.x (latest patch), Spring Security (OAuth2 Resource Server). The `auth` module of the AWS SDK for Java v2 finds the credentials that sign the presigned POST; the signature itself is manual (arch §8). For SQS: the AWS SDK for Java v2 directly (`SqsClient` with long polling). Spring Cloud AWS is not used: when T3.6 started (December 2026), 4.3.x, the line for Spring Boot 4.2.x, had only pre-release versions.
* **Video pipeline:** Python 3.13 with `boto3`: a dispatcher Lambda and an FFmpeg worker container on Fargate Spot (`docs/worker-contract.md`).
* **Database:** PostgreSQL 17 on Amazon RDS, and the same major version in Docker Compose and Testcontainers (`docs/data-model.md`).
* **Authentication:** Firebase Authentication (JWT).
* **Cloud / IaC / CI:** AWS; OpenTofu (`bootstrap` 1.10+, `main` 1.11+) split into `bootstrap` and `main` stacks; GitHub Actions with AWS OIDC (arch §2, §7).

## 3. Core Functional Requirements

### 3.1 Authentication & Authorization
* Sign-in with Google only, through Firebase Auth on the client; the account must have a verified email. The frontend sends `Authorization: Bearer <token>`.
* The backend validates the token (signature, issuer, audience; arch §8). No Firebase Admin SDK and no service account. The user UID is the JWT `sub`.
* Who may upload (per-user `can_upload` flag, global `uploads_enabled` switch, admin account) and the comment limits: `docs/limits-and-abuse.md` §2 and §7.

### 3.2 Secure Video Uploading (Direct-to-Cloud)
1. The client requests an upload, declaring the file's duration and size (`docs/api-contract.md` §4).
2. The backend runs the checks of `docs/limits-and-abuse.md` §2 and, in one database transaction, takes an upload slot and reserves processing minutes (`docs/limits-and-abuse.md` §3), then creates the video record (`UPLOADING`).
3. The backend returns an **S3 Presigned POST**, signed manually with SigV4 (conditions in arch §8). S3 enforces the file size limit, and the signed metadata carries the upload deadline and the maximum duration.
4. The frontend POSTs the file directly to the private raw bucket; the backend never handles the file.
5. Each reservation is settled exactly once, as in `docs/limits-and-abuse.md` §4.

**Cost-abuse controls:** upload slots per account, a global brake on processed minutes per day and per month, the maximum duration and file size per video, the `uploads_enabled` switch, a fixed set of two renditions, and the AWS Budget alerts. Values and rules: `docs/limits-and-abuse.md`.

### 3.3 Transcoding and State Tracking
* An upload starts in `UPLOADING`. The S3 event triggers the dispatcher Lambda, which accepts the upload once, reports `PROCESSING_STARTED` and queues it for the worker (`docs/worker-contract.md` §2).
* The worker validates the file with ffprobe, converts it to HLS 360p and 720p with a thumbnail, and writes the output to the processed bucket under `videos/{videoId}/` (`docs/worker-contract.md` §3 to §5).
* The backend consumes status messages from SQS with idempotent, monotonic transitions (messages in `docs/worker-contract.md` §6, states in `docs/data-model.md` §4). Unknown `videoId`: acknowledge and discard.
* Videos that never finish uploading or get stuck in `PROCESSING` are marked `FAILED` by the cleanup job of `docs/limits-and-abuse.md` §4.
* The owner sees a failure and its reason in the application (`docs/frontend-spec.md` §2). Failures in a DLQ or in the dispatcher send an alert email to the admin only (arch §5.3).

### 3.4 Video Playback
* `hls.js` streams from CloudFront under `/videos/*` (Safari plays HLS natively). In production the site and videos share the CloudFront domain (same-origin). CORS details: arch §4.

### 3.5 Product and Moderation
* Watching videos and listing public videos need no sign-in. Each video in the list shows its thumbnail, and every video has a view counter (`docs/api-contract.md` §2 and §5, `docs/data-model.md` §5).
* A video from a non-admin account is public only when it is `READY` and approved by the admin (`docs/limits-and-abuse.md` §6).
* Owners can edit the title and description of their videos and delete them. The admin can delete any video, approve or reject videos, block uploads for an account and switch uploads off (`docs/api-contract.md` §2, §5 and §6).
* Likes, dislikes and comments need an account. They are designed now and built last, in Phase 8 (`docs/api-contract.md` §7, `docs/data-model.md` §6).
* Views, likes and comments are stored as timestamped events for a future recommender; they are anonymized on export (`docs/data-model.md` §7).

## 4. Non-Functional & Operational Requirements

### 4.1 Cost Control
* An AWS Budget with email alerts is active from day one and survives app destroys (arch §2).
* Fargate Spot only. The API service runs a single task; brief downtime on Spot interruption is accepted and SQS prevents event loss. The video worker is a separate task, normally one at a time (`docs/worker-contract.md` §2).

### 4.2 Infrastructure Lifecycle
* The `main` stack must be fully destroyable with `tofu destroy` and no manual cleanup (buckets and ECR forced to empty, RDS without final snapshot or deletion protection; arch §3, §4).
* The `bootstrap` stack is separate and is not destroyed with the app.
* Log groups have 7-day retention; ECR has a lifecycle policy; the raw video bucket expires objects after 7 days.

### 4.3 Security & Secrets
* All S3 buckets are private; CloudFront reads them through OAC only (arch §4).
* RDS is not publicly accessible; the ECS service accepts traffic only from the API Gateway VPC Link (arch §3).
* ECS uses separate execution and task roles with least privilege (arch §8). The worker has no database access, no secrets and no inbound ports (`docs/worker-contract.md` §7).
* CI/CD uses OIDC with two roles and no static IAM keys (arch §7).
* Application secrets come from SSM Parameter Store; non-secret configuration is passed as environment variables (arch §8). Infrastructure-generated secrets live only in SSM, never in the state, and outputs containing secrets are `sensitive = true` (arch §7). Which values to provide: `docs/setup.md`.

## 5. Acceptance Checks
1. API Gateway → VPC Link → Cloud Map (SRV) → Fargate works with the SG restriction and the `/api` context path.
2. Browser Presigned POST succeeds with temporary credentials, rejects oversize files and wrong keys, and S3 CORS works.
3. `/watch?v=<id>` loads through CloudFront (Function + OAC); a missing `.m3u8` or API 404 returns a real 404, not HTML with 200.
4. Duplicate S3 events and duplicate/out-of-order SQS messages leave the video in the correct final state.
5. `tofu destroy` of `main` completes without manual cleanup.
6. The acceptance tests of `docs/worker-contract.md` §8 pass.
7. A message that exhausts its receive count lands in the DLQ, the CloudWatch alarm fires and the email from the `alerts` topic is received.
