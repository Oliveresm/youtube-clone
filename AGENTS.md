# AGENTS.md

Instructions for any AI coding agent working in this repository (Claude, Gemini, others).
Project: portfolio YouTube clone on AWS (event-driven, cost-optimized). Owner: Oliver.

## Source of truth
Each fact lives in exactly one file. Read the relevant one **before** writing code or infrastructure, and consult it whenever a detail is unclear:

* `docs/architecture.md`: **how** it is built on AWS (resources, policies, roles, pipeline, IaC, CI/CD, costs). Wins over other documents on conflicts. Read it before writing or changing any infrastructure, IAM, pipeline or CI/CD.
* `docs/requirements.md`: **what** the system must do, and the acceptance checks. Refers to the architecture by section. Read it before implementing a feature or verifying acceptance.
* `docs/implementation-plan.md`: the **order** of the work, one task at a time, each with "Done when" criteria. Read it when starting or finishing a task.
* `docs/limits-and-abuse.md` (D6): product limits, upload permission checks, minute reservation and settlement, moderation and admin exemption. Read it before implementing uploads, quotas, the cleanup job, moderation or comments.
* `docs/data-model.md` (D2): the PostgreSQL schema, video state transitions and migrations. Read it before writing a migration, an entity or any query that changes video state.
* `docs/api-contract.md` (D1): the HTTP contract between frontend and backend (endpoints, access levels, video object, upload flow, error codes). Read it before writing or calling any endpoint.
* `docs/worker-contract.md` (D5): how an upload becomes a playable video (dispatcher Lambda, `jobs` queue, FFmpeg worker, validation, output keys, status messages, worker AWS resources and permissions). Read it before implementing the dispatcher, the worker, the status consumer or the pipeline infrastructure.

Every new document goes in `docs/`. The repository root holds only `AGENTS.md`, `CLAUDE.md` and `README.md`.

If something is undefined, ambiguous, or two documents conflict: **ask the user. Do not invent.**
If a design decision changes, update the one file that owns it in the same change.

## Not yet defined (ask before assuming)
These are intentionally open. Do not make these decisions on your own:

* Frontend pages, UX flows and component structure.
* Backend build tool, package structure and test tooling.

When these get defined they will live in `docs/` and this section will be updated.

## Hard rules
* **Never run commands that create, change or delete AWS resources** (`tofu apply`, `tofu destroy`, `aws ... create/delete/put/update`, etc.). Allowed: `tofu init`, `tofu fmt`, `tofu validate`, `tofu plan`, and read-only AWS CLI commands (`describe`/`list`/`get`, `sts get-caller-identity`). Show the plan summary and let the user apply. **No exceptions**: not even if the user asks in chat or it seems necessary to finish the task. If an apply, import or destroy is needed, stop and give the user the exact command to run themselves.
* **Never commit secrets**: no AWS keys, `.tfvars` with real values, `.env`, Firebase service accounts, state files. No static IAM keys anywhere. Provide `*.tfvars.example` files without real values.
* Do not touch the state bucket or any state file except through the planned bootstrap tasks.
* Do not add services, features or dependencies that are not described in the documents.
* Only claim that tests or commands passed if you ran them and saw the output. Report failures honestly.
* Keep changes small and focused on the current task.

## Working with several agents
* One task per agent. Work on a branch named `<agent>/<task-id>` (e.g. `claude/T1.1`, `gemini/T3.2`). Never commit directly to `main`.
* Do not edit files outside the scope of your task. If you need a change elsewhere, tell the user.
* Commit often with clear messages (English, imperative mood). Pull and rebase before starting a new task.

## Repository layout
```
infra/bootstrap/    state bucket, OIDC provider, CI roles, Budget (applied manually once, never destroyed with the app)
infra/main/         application infrastructure (the stack that `tofu destroy` removes)
backend/            Spring Boot
frontend/           Next.js static export
lambda/             dispatcher Lambda that queues jobs and launches the worker
worker/             worker container with FFmpeg
docs/               project documents (architecture, requirements, implementation plan, later specs)
spikes/             validated experiments, reference only: do not modify
```

## Critical constraints
The architecture document has the full list and rationale. The ones that most often get "improved" by mistake:

* Public subnets only. **No NAT Gateway, no ALB.**
* Fargate **Spot only**, single task for the API service. The worker is a separate task started with `RunTask`, at most one at a time.
* **Presigned POST** (not PUT), signed manually with SigV4.
* SSM Parameter Store, **not** Secrets Manager.
* **No global CloudFront custom error responses.**

## Stack, commands and language
* Stack: see `docs/requirements.md` section 2. AWS provider `~> 5.0`, region `us-east-1`. Repository and CI identity: architecture section 7.
* Infra commands (inside `infra/<stack>`): `tofu init`, `tofu fmt -check`, `tofu validate`, `tofu plan`.
* Backend config: `infra/bootstrap` uses a partial S3 backend, so its init needs the bucket: `tofu init -backend-config="bucket=youtube-clone-<account-id>"` (get the account ID with `aws sts get-caller-identity`). `infra/main` will use its own key, `main/terraform.tfstate`, in the same bucket.
* Backend and frontend commands: TBD.
* Reply to the user in **Spanish**. Code, comments, commit messages and documentation in **English**.
