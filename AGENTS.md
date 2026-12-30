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
* `docs/frontend-spec.md` (D3): the frontend stack, pages, flows, session handling, error texts, theme and hosting of the build. Read it before writing any frontend code.
* `docs/setup.md`: **which values** a person must provide to run the project with their own accounts, where each one is written and where to get it. The only place that explains it; other documents link to it. Read it before adding, changing or removing any configuration value.

Every new document goes in `docs/`. The repository root holds only `AGENTS.md`, `CLAUDE.md` and `README.md`.

If something is undefined, ambiguous, or two documents conflict: **ask the user. Do not invent.**
If a design decision changes, update the one file that owns it in the same change.

## Not yet defined (ask before assuming)
A few decisions are deliberately left for later. Each one is listed, with the task that settles it, in `docs/implementation-plan.md`: the "Later" section, T7.1 (the `app-deploy` permissions for the worker image and the dispatcher code) and T7.2 (how the infra plan runs on a pull request). Do not decide them earlier, and do not decide them without the user.
Anything not covered by `docs/` or this file is undefined: ask the user before deciding it.

## Hard rules
* **Never run commands that create, change or delete AWS resources** (`tofu apply`, `tofu destroy`, `aws ... create/delete/put/update`, etc.). Allowed: `tofu init`, `tofu fmt`, `tofu validate`, `tofu plan`, and read-only AWS CLI commands (`describe`/`list`/`get`, `sts get-caller-identity`). Show the plan summary and let the user apply. **No exceptions**: not even if the user asks in chat or it seems necessary to finish the task. If an apply, import or destroy is needed, stop and give the user the exact command to run themselves.
* **Never commit secrets**: no AWS keys, `.tfvars` with real values, `.env`, Firebase service accounts, state files. No static IAM keys anywhere. Provide `*.tfvars.example` files without real values.
* Do not touch the state bucket or any state file except through the planned bootstrap tasks.
* Do not add services, features or dependencies that are not described in the documents.
* Only claim that tests or commands passed if you ran them and saw the output. Report failures honestly.
* Keep changes small and focused on the current task.

## Configuration values
**No task is done if it adds, changes or removes a variable without updating, in the same task, `docs/setup.md` and the matching example file** (`terraform.tfvars.example` or `.env.example`, always with placeholders that the validation rejects, such as `"<your-project-id>"`). If the value was listed as pending in `docs/setup.md` §6, move it to §5.

Where each kind of value goes:

| Kind | Where |
|---|---|
| Secret | Only SSM Parameter Store (`SecureString`). Never in git, in `terraform.tfvars` or in the state (arch §7) |
| Infrastructure configuration | `terraform.tfvars` of its stack |
| API configuration | Environment variables of the task definition. A value that depends on the person enters through `terraform.tfvars` |
| Public frontend values | `VITE_*`. They end up in the browser: never a secret |
| Frontend values only for local development | Local `.env` file, without the `VITE_` prefix |
| Values that GitHub Actions needs | GitHub secrets or variables |

* The admin UID list is not a secret (arch §8): it is in `terraform.tfvars` and in an SSM `String`, so its value is in the state.
* Never write a value of a specific person or account (account ID, email, GitHub owner or IDs, ARN) in code or documents. A variable for one has no default.

## Working with several agents
* One task per agent. Work on a branch named `<agent>/<task-id>` (e.g. `claude/T1.1`, `gemini/T3.2`). Never commit directly to `main`.
* Do not edit files outside the scope of your task. If you need a change elsewhere, tell the user.
* Every new or updated task in `docs/implementation-plan.md` follows the format of that file: its own heading with a mark (✅ done, 🔄 in progress, ⬜ to do), at most one sentence of context, and one idea per checkbox, "Done when" included. When you finish a task, check its boxes (only what is verified), change its mark, and update the progress table and the "Next task" line.
* Commit often with clear messages (English, imperative mood). Pull and rebase before starting a new task.

## Repository layout
```
infra/bootstrap/    state bucket, OIDC provider, CI roles, Budget (applied manually once, never destroyed with the app)
infra/main/         application infrastructure (the stack that `tofu destroy` removes)
backend/            Spring Boot (Java 17, Maven)
frontend/           React + TypeScript single-page app built with Vite
lambda/             dispatcher Lambda that queues jobs and launches the worker (Python)
worker/             worker container with FFmpeg (Python)
docs/               project documents (architecture, requirements, implementation plan, later specs)
spikes/             validated experiments, reference only: do not modify
```

## Critical constraints
The architecture document has the full list and rationale. The ones that most often get "improved" by mistake:

* Public subnets only. **No NAT Gateway, no ALB.**
* Fargate **Spot only**, single task for the API service. The worker is a separate task started with `RunTask`, normally one at a time (`docs/worker-contract.md` §2).
* **Presigned POST** (not PUT), signed manually with SigV4.
* SSM Parameter Store, **not** Secrets Manager.
* **No global CloudFront custom error responses.**

## Stack, commands and language
* Stack: see `docs/requirements.md` section 2. AWS provider `~> 5.0`, region `us-east-1`. Repository and CI identity: architecture section 7.
* Infra commands (inside `infra/<stack>`): `tofu init`, `tofu fmt -check`, `tofu validate`, `tofu plan`.
* Backend config: `infra/bootstrap` uses a partial S3 backend, so its init needs the bucket: `tofu init -backend-config="bucket=youtube-clone-<account-id>"` (`docs/setup.md` §4). `infra/main` uses the same option and its own key, `main/terraform.tfstate`, in the same bucket.
* Reply to the user in **Spanish**. Code, comments, commit messages and documentation in **English**.

## Build and test (D4)
These commands work once each folder exists. Run them from inside the folder.

**`backend/`**: Java 17 (the same version as `spikes/spike2-java`), Spring Boot, Maven through the wrapper (`mvnw`; on Windows `.\mvnw.cmd`). Never require a global Maven.
* Versions (Java, Spring Boot, Spring Cloud AWS, PostgreSQL): `docs/requirements.md` §2.
* Tests: JUnit 5, and Testcontainers with PostgreSQL for anything that touches the database. **Docker must be running.**
* SQS, locally and in tests: **ElasticMQ**, not LocalStack. S3 sits behind an interface of the application; tests use a test double of that interface and never call AWS.
* Local services: `backend/compose.yaml` runs PostgreSQL and ElasticMQ. The PostgreSQL image uses the major version of `docs/requirements.md` §2, the same one Testcontainers uses.
* Configuration comes from the environment variables of `docs/architecture.md` §8.
* Profile `local`: the presigned POST is signed with fixed fake credentials, so no AWS account is needed to run or test the backend. Real AWS credentials are never used in tests.
* Packages by feature, under the base package `com.oliveresm.youtubeclone`: `user`, `video`, `moderation`, `usage`, `messaging`, `config`.
* `docker compose up -d`: start PostgreSQL and ElasticMQ for a local run.
* `./mvnw test`: unit and Testcontainers tests.
* `./mvnw verify`: full build with all tests.
* `./mvnw spring-boot:run -Dspring-boot.run.profiles=local`: run locally on `localhost:8080`.
* `docker build --platform linux/amd64 -t youtube-clone-backend .`: build the API image. It does not run the tests.

**`frontend/`**: React, TypeScript and Vite, with npm (`frontend-spec.md` §1).
* Tests: Vitest and Testing Library.
* `npm ci`: install exact dependencies from the lockfile.
* `npm run dev`: Vite dev server, forwarding `/api` to `localhost:8080`.
* `npm test`: run the Vitest suite once.
* `npm run build`: type-check and build the static files.

**`lambda/`**: Python 3.13, tests with pytest. They never call AWS. `boto3` is the only library: the Lambda runtime includes it, so nothing is packaged.
* `python -m pip install -r requirements-dev.txt`: install what the tests need, once.
* `python -m pytest`: run the tests.

**`worker/`**: Python 3.13, tests with pytest. The tests run **inside the worker container**, which includes FFmpeg; do not rely on an FFmpeg installed on the host.
* The `Dockerfile` has three stages, in this order:
  * `base`: Python, FFmpeg, the dependencies and the worker code.
  * `test`: `FROM base`; adds pytest and the tests. Its default command runs pytest.
  * `final`: `FROM base`; defines the worker `ENTRYPOINT`. It is the last stage and contains neither pytest nor the tests.
* The `ENTRYPOINT` is defined only in `final`.
* `docker build --target test -t youtube-clone-worker-test .`: build the test image.
* `docker run --rm youtube-clone-worker-test`: run the tests.
* `docker build -t youtube-clone-worker .`: build the final image.
* Complete local test: `worker/compose.yaml` runs the final image against ElasticMQ and a fake S3 (`tests/fake_aws.py`), without AWS. In order:
  * `docker compose build`, then `docker compose up -d elasticmq s3`.
  * `docker compose run --rm check load`, `docker compose run --rm worker` (exits with 0) and `docker compose run --rm check verify`.
  * Interruption: `docker compose run --rm check load-long`, `docker compose up -d worker`, wait for `convert_started` in `docker compose logs worker`, `docker compose stop worker` (exit code 143) and `docker compose run --rm check interrupted`. Then `docker compose run --rm worker` and `docker compose run --rm check verify-long`.
  * `docker compose down`.
