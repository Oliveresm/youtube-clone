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

If something is undefined, ambiguous, or two documents conflict: **ask the user, with a recommendation. Do not invent.**
If a design decision changes, update the one file that owns it in the same change.

## Working with the user
These rules apply to every plan and every task, so the user does not need to repeat them. "Haz el plan de T6.1" is a complete request.

**Order of work**
1. Read this file, the task in `docs/implementation-plan.md`, the documents it links and the code it touches.
2. Check that what the task depends on is really done.
3. Present the plan and stop. Write files only after the user approves it.
4. Do only what was approved. If something important changes, stop and ask.
5. Run the tests and report what was checked, what was not, and why.

**Every task plan includes**
* Goal, and what is left out
* Files to create or change
* Steps in order
* Errors and limits, with the document that defines each one
* Automatic tests, and the tests the user does, with the expected result
* What must be switched on (AWS, API, database), the estimated cost and how to switch it off
* New or changed variables ("Configuration values")
* Open decisions, each with a recommendation
* If the task is too large to review at once, how to split it

**Only the user does this**
* Every `tofu` command that reads or changes AWS or a state, and every `aws` command ("Hard rules").
* Uploading images or files to AWS.
* Creating branches, `git commit`, `git push`, merges and pull requests. The agent suggests the message and lists the files.

Give these commands for **PowerShell**, in order, each with its expected result. Say which ones cost money or delete data.

**Cost:** spend as little as possible. Prefer what can be built and tested on the user's computer. Group the tests that need AWS in one session, and end it with the commands that switch everything off.

**Language:** speak to the user in simple **Spanish** and explain technical terms. Code, comments, commit messages and documentation in **English**.

## Not yet defined (ask before assuming)
A few decisions are deliberately left for later. Each one is the "First step" of its task in `docs/implementation-plan.md`: T7.1 (who chooses the version that runs, and the `app-deploy` permissions for the worker image and the dispatcher code), T7.2 (how the infra plan runs on a pull request), T7.5 (what happens when the AWS free plan ends), T8.1 (limit of reactions) and L.1 (export for the recommender). Do not decide them earlier, and do not decide them without the user.
Anything not covered by `docs/` or this file is undefined: ask the user before deciding it.

## Hard rules
* **Never run `tofu init`, `plan`, `apply`, `import`, `state` or `destroy`, or any `aws` command, read-only ones included.** The user runs them and shares the result. **No exceptions**: not even if the user asks in chat or it seems necessary to finish the task. Stop and give the user the exact commands.
  * Allowed: `tofu fmt`, `tofu validate`, and `tofu init -backend=false` **only in a temporary copy outside the repository**, because `validate` needs it. None of them reaches AWS or a state. The copy never includes `terraform.tfvars` or state files.
* **Never commit secrets**: no AWS keys, `.tfvars` with real values, `.env`, Firebase service accounts, state files. No static IAM keys anywhere. Provide `*.tfvars.example` files without real values.
* **The repository is public.** No account IDs, ARNs, Firebase UIDs, emails or videos, and no output of a command that contains them. Write placeholders such as `<account-id>`.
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
* One task per agent, on a branch named `<agent>/<task-id>` (e.g. `claude/T1.1`, `gemini/T3.2`). Never on `main`. Check the current branch before writing; if it is not the right one, give the user the command to create or change it.
* Do not edit files outside the scope of your task. If you need a change elsewhere, tell the user.
* Every new or updated task in `docs/implementation-plan.md` follows the format and size of that file ("Rules for every task"): its own heading with a mark (✅ done, 🔄 in progress, ⬜ to do), the same sections in the same order, and one idea per checkbox. When you finish a task, check its boxes (only what is verified), change its mark, and update the progress table and the "Next task" line.
* Suggest small commits with clear messages (English, imperative mood). Before a new task, remind the user to update the branch from `main`.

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

## Stack and commands
* Stack: see `docs/requirements.md` section 2. AWS provider `~> 5.0`, region `us-east-1`. Repository and CI identity: architecture section 7.
* Infra commands: the agent runs `tofu fmt -check` and `tofu validate`; the user runs the rest ("Hard rules"), inside `infra/<stack>`.
* Backend config: `infra/bootstrap` uses a partial S3 backend, so its init needs the bucket: `tofu init -backend-config="bucket=youtube-clone-<account-id>"` (`docs/setup.md` §4). `infra/main` uses the same option and its own key, `main/terraform.tfstate`, in the same bucket.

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
