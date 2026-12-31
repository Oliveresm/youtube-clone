# youtube-clone

A video sharing site built on AWS as a school portfolio project: users sign in with Google, upload short videos, and watch them as adaptive (HLS) streams. The focus is the cloud architecture, cost control and abuse protection, not the feature list.

> This is a school project. It is not affiliated with, endorsed by or connected to YouTube or Google in any way.

## Architecture
1. A React + TypeScript single-page app is served from S3 through one CloudFront distribution, which also routes `/api/*` and `/videos/*`.
2. A Spring Boot API runs as a single Fargate Spot task behind API Gateway (VPC Link and Cloud Map, no load balancer), with PostgreSQL on RDS.
3. The browser uploads directly to S3 with a presigned POST; the backend never handles the file.
4. An S3 event triggers a dispatcher Lambda that queues the job in SQS and starts an FFmpeg worker on Fargate Spot, which writes HLS 360p/720p and a thumbnail.
5. Status messages return to the backend through SQS. Everything is OpenTofu, deployed from GitHub Actions with OIDC, for about $25/month.

## Status
* Done: bootstrap stack (state bucket, budget, OIDC and CI roles), the backend, data, API, worker and frontend specifications, the backend (Phase 3), the application infrastructure (Phase 4) and the video conversion pipeline (Phase 5). The backend runs on AWS behind CloudFront, with email alerts. Each upload is converted automatically, and an interrupted conversion is retried.
* Next: the frontend (Phase 6).
* Not built yet: the frontend and CI/CD.

## Run it yourself
[Setup guide](docs/setup.md): requirements, accounts, steps and every value you need, to run it on your computer or deploy it to your own AWS account.

## Documentation
* [Architecture](docs/architecture.md): how it is built on AWS.
* [Requirements](docs/requirements.md): what it must do and the acceptance checks.
* [Implementation plan](docs/implementation-plan.md): the order of the work.
* [Limits and abuse protection](docs/limits-and-abuse.md)
* [Data model](docs/data-model.md)
* [API contract](docs/api-contract.md)
* [Worker contract](docs/worker-contract.md)
* [Frontend specification](docs/frontend-spec.md)
* [AGENTS.md](AGENTS.md): rules and commands for AI coding agents.
