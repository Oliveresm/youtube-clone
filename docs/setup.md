# Setup Guide

How to run this project with your own accounts. This is the only document that explains which values you must provide and where they go. What the system is and why it is built this way: `README.md` and `docs/architecture.md`.

You can stop after section 3 if you only want to run the project on your computer: it is free and needs no cloud account.

## 1. What you will get

A video sharing site: a web page, an API (`backend/`), a PostgreSQL database and a pipeline that converts videos, all on AWS. The AWS resources are described as code and created with OpenTofu, in two groups called stacks:

| Stack | Contains | How often |
|---|---|---|
| `infra/bootstrap` | The bucket that stores the OpenTofu state, a cost alert, and the roles that let GitHub Actions use your AWS account | Applied once, kept |
| `infra/main` | The application: network, database, API, video storage, public address of the site | Applied on every change, can be destroyed |

The **state** is the file where OpenTofu remembers what it created. It can hold sensitive values, so it lives in a private bucket and never in git.

**What works today:** the backend and an empty site on your computer, with test videos in the local database, the `bootstrap` stack, and the network, database, buckets, queues, API and video conversion of `main`, with one public address for the site, the API and the videos. **What does not work yet:** the pages of the site have no content, and the site is not published on AWS. Section 6 lists what it will ask you for.

**Cost:** about $25 a month for the finished system (`docs/architecture.md` §9). Creating `infra/main` already starts the database, its largest fixed cost.

## 2. Requirements

| Tool | Needed for |
|---|---|
| Git, and Docker running | Everything |
| Python 3.13 | Optional: the tests of `lambda/` (`AGENTS.md`, "Build and test") |
| Java 17 | Backend. Maven is not needed: the repository includes `mvnw` |
| OpenTofu 1.11 or later | Deploying |
| AWS CLI v2 | Deploying |
| GitHub CLI (`gh`) | Optional: reads the IDs of a private repository |
| Node.js 26 or later | The site (`frontend/`), and the optional upload check of section 5 |

Commands are written for Bash. On Windows, use Git Bash. Where PowerShell needs a different command, both are shown.

Accounts, only for deploying:
* **AWS**, with an administrator user for yourself.
* **GitHub**, with your own copy of this repository.
* **Firebase** (Google), free, for sign-in.

## 3. Run the project on your computer

### Backend

No value is required: the `local` profile has a default for each one. Ports `8080` (API), `5434` (PostgreSQL) and `9324` (queues) must be free; if one is in use, see section 7.

```bash
git clone https://github.com/<owner>/<repo>.git
cd <repo>/backend
docker compose up -d
```

**Optional: real sign-ins.** Skip this if you only want to run the API. To accept them, set `FIREBASE_PROJECT_ID` (section 5) in the terminal where you will start the API:

```bash
export FIREBASE_PROJECT_ID=<your-project-id>
```

```powershell
$env:FIREBASE_PROJECT_ID = "<your-project-id>"
```

**Start the API.** In Bash:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

In PowerShell, where the quotes are required:

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

When it has started, `http://localhost:8080/api/actuator/health` answers `UP`. This profile signs uploads with fake credentials, so real uploads do not work.

**Tests.** Docker must be running, but the services of `docker compose` are not needed: the tests start their own.

```bash
./mvnw verify
```

**Stop.** Press Ctrl+C in the terminal of the API, then stop the services from `backend/`:

```bash
docker compose down
```

The database keeps its data for the next time. To delete the data too, use `docker compose down -v`.

### Site
No value is required. Port `5173` must be free. From the root of the repository, in Bash or PowerShell:

```bash
cd frontend
npm ci
npm run dev
```

Open `http://localhost:5173`. The site sends its `/api` requests to `http://localhost:8080`, so start the backend too when a page needs data. With it running, `http://localhost:5173/api/actuator/health` answers `UP`. To use your deployed site instead of the local API, set `DEV_SITE_ORIGIN` (section 5).

**Optional: sign in on the site.** Create a Firebase project (section 4, step 2). Then:
1. In the Firebase console, check that `localhost` is in Authentication, Settings, Authorized domains.
2. Create `frontend/.env` with the two `VITE_FIREBASE_*` values (section 5, "Variables of the site") and restart `npm run dev`.
3. Start the API with `FIREBASE_PROJECT_ID` of the same project, as explained above. To be an administrator too, set `ADMIN_FIREBASE_UIDS` (section 5) in the same terminal.

**Optional: test videos.** Two commands let you test the pages without AWS. They are the same in Bash and PowerShell, and each one starts from the root of the repository. `DEV_SITE_ORIGIN` must be empty.

1. Sign in on the site once, with the API running, because part of the videos will be yours. Then load videos in every state into the local database:
   ```bash
   cd backend
   docker compose run --rm test-data
   ```
   It ends with a table of the videos it created. They belong to the newest account that signed in and to an invented user. Run it again whenever you want them back as they were: it replaces only its own videos. After about 2 hours with the API running, the unfinished uploads become failed ones, as in the real system.
2. Create the sample that the site plays for every video, 30 seconds long. The first time takes a few minutes, because it builds the image of the worker:
   ```bash
   cd worker
   docker compose run --rm --build sample
   ```
   It is stored in `frontend/sample-video/`, which is never committed or published.

To check them, `http://localhost:5173/api/videos` shows 20 videos and a `nextCursor`. The `playbackUrl` of any of them, opened on port `5173`, downloads a playlist.

**Tests and build.** Neither needs the backend. The build needs the two `VITE_FIREBASE_*` values, and stops without them:

```bash
npm test
npm run build
```

**Stop.** Press Ctrl+C.

## 4. Deploy to AWS

Follow the steps in order; each one starts from the root of the repository. Section 5 explains every value they mention.

`<account-id>` is your 12-digit AWS account ID. Review each plan before you accept an apply.

### Step 1: Your copy of the repository
Fork it, or push it to a new repository of yours. Then get the four `github_*` values of step 5. For a public repository, in Bash:

```bash
curl -s https://api.github.com/repos/<owner>/<repo> |
  grep -oE '"(id|name|login)": *("[^"]*"|[0-9]+)' | head -4 |
  sed -E '1s/.*: */github_repo_id = /; 2s/.*: */github_repo = /; 3s/.*: */github_owner = /; 4s/.*: */github_owner_id = /'
```

In PowerShell:

```powershell
Invoke-RestMethod https://api.github.com/repos/<owner>/<repo> |
  Select-Object @{n='github_owner'; e={$_.owner.login}}, @{n='github_owner_id'; e={$_.owner.id}}, @{n='github_repo'; e={$_.name}}, @{n='github_repo_id'; e={$_.id}} |
  Format-List
```

No output, or a 404 error, means that the name is wrong or the repository is private. For a private repository, sign in with `gh auth login` and use this in either terminal:

```bash
gh api repos/<owner>/<repo> --jq '{github_owner: .owner.login, github_owner_id: .owner.id, github_repo: .name, github_repo_id: .id}'
```

Your repository must use the subject format **with IDs**, because the AWS roles trust exactly that text. GitHub does this by default for repositories created, renamed or transferred after July 15, 2026. For an older one, turn on immutable subject claims in its Actions OIDC settings ([GitHub documentation](https://docs.github.com/en/actions/reference/security/oidc#immutable-subject-claims)).

### Step 2: Firebase
1. Create a project in the [Firebase console](https://console.firebase.google.com).
2. In Authentication, enable the **Google** sign-in provider.
3. Write down the **project ID** from Project settings. It is not the project name or the project number.
4. In Project settings, General, Your apps, register a **web app**, without Firebase Hosting. Its `apiKey` and `authDomain` are the values of the site (section 5).

No service account or private key is needed. Do not create one.

### Step 3: Access to AWS
Sign in with the AWS CLI using temporary credentials, for example with IAM Identity Center (`aws configure sso`). Do not create permanent access keys. If you use a named profile, run `export AWS_PROFILE=<profile>` so that OpenTofu uses it too.

This command must show the account you want to use. Its `Account` field is your `<account-id>`:

```bash
aws sts get-caller-identity
```

### Step 4: State bucket
OpenTofu needs this bucket before it can create anything, so it is the only resource you create by hand. The name must be exactly this one:

```bash
aws s3api create-bucket --bucket youtube-clone-<account-id> --region us-east-1
```

### Step 5: `bootstrap` stack
```bash
cd infra/bootstrap
cp terraform.tfvars.example terraform.tfvars
```

Fill in `terraform.tfvars`, then:

```bash
tofu init -backend-config="bucket=youtube-clone-<account-id>"
tofu import aws_s3_bucket.state youtube-clone-<account-id>
```

In a new AWS account, go straight to the plan. In an account you already use, check two things first, because OpenTofu cannot create something that already exists:

* If `aws iam list-open-id-connect-providers` shows `token.actions.githubusercontent.com`, import it. The stack will then manage it and leave `sts.amazonaws.com` as its only client ID, so check that nothing else depends on another one:
  ```bash
  tofu import aws_iam_openid_connect_provider.github arn:aws:iam::<account-id>:oidc-provider/token.actions.githubusercontent.com
  ```
* If you already have a budget named `youtube-clone-budget`, import it:
  ```bash
  tofu import aws_budgets_budget.monthly <account-id>:youtube-clone-budget
  ```

```bash
tofu plan
tofu apply
```

The plan must not destroy or replace anything.

### Step 6: GitHub
In the settings of your repository:

1. Under Secrets and variables, Actions: create the repository secret `AWS_ACCOUNT_ID`.
2. Under Environments: create `infra`, add yourself as a **required reviewer**, and allow only the `main` branch. This approval is what protects your AWS account, because the role behind it is almost an administrator. On the Free, Pro and Team plans, required reviewers exist only in **public** repositories.
3. In the Actions tab, run the `oidc-test` workflow from `main` and approve the `infra` job. Both jobs must succeed. In a fork you must enable Actions first.

### Step 7: `main` stack
This step starts to cost money.

```bash
cd infra/main
cp terraform.tfvars.example terraform.tfvars
```

Fill in `terraform.tfvars`. You have no images yet, so write `none` in `api_image_tag` and `worker_image_tag`: the API is created switched off, and without it nobody can upload a video. Then:

```bash
tofu init -backend-config="bucket=youtube-clone-<account-id>"
tofu plan
tofu apply
```

AWS then sends a message to `alert_email`. Open its **Confirm subscription** link within 48 hours: until you do, no alert reaches you, and nothing else warns you about it.

### Step 8: API image
From the root of the repository, with your changes committed:

```bash
REPOSITORY=$(tofu -chdir=infra/main output -raw backend_repository_url)
TAG=$(git rev-parse --short HEAD)

aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin "${REPOSITORY%%/*}"
docker build --platform linux/amd64 --provenance=false -t "$REPOSITORY:$TAG" backend
docker push "$REPOSITORY:$TAG"
echo "$TAG"
```

`--provenance=false` makes each upload count as one image. Without it, Docker can upload several, and the repository keeps only the last 5.

Write that tag in `api_image_tag` and apply `infra/main` again. A tag cannot be reused: every new image needs a new one.

### Step 9: Switch the API on and off
The API is created switched off and needs the image of step 8. The database must be running before the API starts. These commands are the same in Bash and PowerShell.

Switch on. Skip the first command if the database is already running:

```bash
aws rds start-db-instance --region us-east-1 --db-instance-identifier youtube-clone
aws rds wait db-instance-available --region us-east-1 --db-instance-identifier youtube-clone
aws ecs update-service --region us-east-1 --cluster youtube-clone --service youtube-clone-api --desired-count 1
```

Read the logs (in Git Bash, run `export MSYS_NO_PATHCONV=1` first):

```bash
aws logs tail /ecs/youtube-clone-api --region us-east-1 --since 15m --follow
```

Test it from the root of the repository, one or two minutes after switching it on. In Bash:

```bash
API=$(tofu -chdir=infra/main output -raw api_base_url)
curl -i "$API/api/actuator/health"
curl -i "$API/api/videos"
curl -i "$API/api/me"
```

In PowerShell:

```powershell
$api = tofu -chdir=infra/main output -raw api_base_url
curl.exe -i "$api/api/actuator/health"
curl.exe -i "$api/api/videos"
curl.exe -i "$api/api/me"
```

The first answers 200 with `UP`, the second 200 with a list of videos, empty at first, and the third 401 with `UNAUTHENTICATED`, because it needs a signed-in user.

Switch off, the API first:

```bash
aws ecs update-service --region us-east-1 --cluster youtube-clone --service youtube-clone-api --desired-count 0
aws ecs wait services-stable --region us-east-1 --cluster youtube-clone --services youtube-clone-api
aws rds stop-db-instance --region us-east-1 --db-instance-identifier youtube-clone
```

A stopped database still pays for its storage, and AWS starts it again after 7 days.

While the API is off, the results of the conversions wait in a queue for up to 14 days, and are then deleted without a warning. If a video was being processed, switch the API on for about 15 minutes at least every 7 days, for example when AWS starts the database again.

### Step 10: Address of the site
CloudFront serves the site, the API and the videos from one address. With the API switched on, from the root of the repository, in Bash:

```bash
SITE=$(tofu -chdir=infra/main output -raw site_url)
echo "$SITE"
curl -i "$SITE/api/actuator/health"
```

In PowerShell:

```powershell
$site = tofu -chdir=infra/main output -raw site_url
$site
curl.exe -i "$site/api/actuator/health"
```

It answers 200 with `UP`. The address itself answers 404, because there is no web page yet.

Then allow sign-ins from your site: in the Firebase console, open Authentication, Settings, Authorized domains, and add the domain of that address, without `https://`. It ends in `.cloudfront.net`. If you destroy `infra/main` and create it again, the domain changes: add the new one and remove the old one.

### Step 11: Test the alerts
An alarm emails you when the database starts to be billed for extra CPU use, and again when that stops. This test changes the state of the alarm by hand, so you do not need a real failure. Confirm the subscription of step 7 first.

In Bash, set the name of the alarm like this:

```bash
ALARM=youtube-clone-rds-surplus-credits
```

In PowerShell:

```powershell
$ALARM = "youtube-clone-rds-surplus-credits"
```

The other commands are the same in both. First, check the subscription and the alarm:

```bash
aws sns list-subscriptions --region us-east-1 --query "Subscriptions[?ends_with(TopicArn, ':youtube-clone-alerts')].SubscriptionArn" --output text
aws cloudwatch describe-alarms --region us-east-1 --alarm-names $ALARM --query "MetricAlarms[0].StateValue" --output text
```

The first must show an ARN, not `PendingConfirmation`. The second must show `OK`, also with the database stopped; a new alarm can take a few minutes.

Then set the alarm off:

```bash
aws cloudwatch set-alarm-state --region us-east-1 --alarm-name $ALARM --state-value ALARM --state-reason "Manual test"
```

You receive one email for `ALARM` and, when AWS checks the real value again shortly after, another for `OK`. To see what the alarm sent:

```bash
aws cloudwatch describe-alarm-history --region us-east-1 --alarm-name $ALARM --history-item-type Action --max-items 5 --query "AlarmHistoryItems[].[Timestamp,HistorySummary]" --output table
```

Finally, check that your database publishes the metric. The list must not be empty if the database has been running in the last two weeks:

```bash
aws cloudwatch list-metrics --region us-east-1 --namespace AWS/RDS --metric-name CPUSurplusCreditsCharged --dimensions Name=DBInstanceIdentifier,Value=youtube-clone
```

### Step 12: Test the dispatcher
The dispatcher is the function that queues each upload and starts its conversion. This test calls it without an event, so it fails before doing anything, which lets you test its failure email for free.

In Bash (in Git Bash, run `export MSYS_NO_PATHCONV=1` first):

```bash
aws lambda invoke --region us-east-1 --function-name youtube-clone-dispatcher --invocation-type Event /dev/null
```

In PowerShell:

```powershell
aws lambda invoke --region us-east-1 --function-name youtube-clone-dispatcher --invocation-type Event "$env:TEMP\dispatcher.json"
```

It answers `"StatusCode": 202`. AWS tries three times in about 4 minutes and then sends one email. To see the three attempts, which end with `ValueError: Unknown event`, among the runs of every 5 minutes (step 15):

```bash
aws logs tail /aws/lambda/youtube-clone-dispatcher --region us-east-1 --since 15m
```

### Step 13: Worker image
The worker converts the videos. The dispatcher starts it when there is one, so it needs its image before the first upload. From the root of the repository, with your changes committed, in Bash:

```bash
REPOSITORY=$(tofu -chdir=infra/main output -raw worker_repository_url)
TAG=$(git rev-parse --short HEAD)

aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin "${REPOSITORY%%/*}"
docker build --platform linux/amd64 --provenance=false -t "$REPOSITORY:$TAG" worker
docker push "$REPOSITORY:$TAG"
echo "$TAG"
```

In PowerShell:

```powershell
$repo = tofu "-chdir=infra/main" output -raw worker_repository_url
$registry = $repo.Split("/")[0]
$tag = git rev-parse --short HEAD

# With cmd, because PowerShell 5.1 can change the password when it passes it on
cmd /c "aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin $registry"
docker build --platform linux/amd64 --provenance=false -t "${repo}:$tag" worker
docker push "${repo}:$tag"
$tag
```

`--provenance=false` makes each upload count as one image. Without it, Docker can upload several, and the repository keeps only the last 3.

Write that tag in `worker_image_tag` and apply `infra/main` again. The plan must only replace the task definition of the worker: 1 to add, 1 to destroy.

### Step 14: Test the queues and their alarms
Three alarms warn you about videos that are not converted. This step sets each one off with a real message, and checks that the worker switches itself off. Keep the order, because every test needs the `jobs` queue empty. It costs about $0.001. The API and the database can be off.

If you created `infra/main` before these queues and alarms existed, plan and apply it first. The plan must not destroy anything.

**First of all, pause the 5-minute check** (step 15). Otherwise it would start workers for the test messages. The command is the same in Bash and PowerShell:

```bash
aws events disable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
```

In Bash (in Git Bash, run `export MSYS_NO_PATHCONV=1` first):

```bash
JOBS=$(aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs --query QueueUrl --output text)
JOBS_DLQ=$(aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs-dlq --query QueueUrl --output text)
STATUS_DLQ=$(aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-status-dlq --query QueueUrl --output text)
read -r SUBNETS GROUP <<< "$(aws lambda get-function-configuration --region us-east-1 --function-name youtube-clone-dispatcher --query "Environment.Variables.[WORKER_SUBNET_IDS,WORKER_SECURITY_GROUP_ID]" --output text)"
```

In PowerShell:

```powershell
$JOBS = aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs --query QueueUrl --output text
$JOBS_DLQ = aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs-dlq --query QueueUrl --output text
$STATUS_DLQ = aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-status-dlq --query QueueUrl --output text
$SUBNETS, $GROUP = (aws lambda get-function-configuration --region us-east-1 --function-name youtube-clone-dispatcher --query "Environment.Variables.[WORKER_SUBNET_IDS,WORKER_SECURITY_GROUP_ID]" --output text) -split "\s+"
```

The other commands are the same in both. First, the four alarms must show `OK`; new ones can take a few minutes:

```bash
aws cloudwatch describe-alarms --region us-east-1 --alarm-name-prefix youtube-clone- --query "MetricAlarms[].[AlarmName,StateValue]" --output table
```

**1. The worker switches itself off.** It needs the image of step 13. Start one with the queue empty:

```bash
aws ecs run-task --region us-east-1 --cluster youtube-clone --task-definition youtube-clone-worker --count 1 --capacity-provider-strategy "capacityProvider=FARGATE_SPOT,weight=1" --network-configuration "awsvpcConfiguration={subnets=[$SUBNETS],securityGroups=[$GROUP],assignPublicIp=ENABLED}" --query "[tasks[0].lastStatus,failures[0].reason]" --output text
```

If it shows a reason instead of a status, AWS has no Spot capacity now: try later. After two or three minutes, the logs must show `queue_empty` and `exit` with `"code": 0`, and the second command must show no task:

```bash
aws logs tail /ecs/youtube-clone-worker --region us-east-1 --since 10m
aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family youtube-clone-worker --query "taskArns[]" --output text
```

**2. Three failures.** Send a message, then run the second command **four times**. It shows `1`, `2`, `3` and `None`, because the fourth time SQS moves the message to the DLQ:

```bash
aws sqs send-message --region us-east-1 --queue-url $JOBS --message-body "test-dlq" --query MessageId --output text
aws sqs receive-message --region us-east-1 --queue-url $JOBS --visibility-timeout 0 --wait-time-seconds 10 --attribute-names ApproximateReceiveCount --query "Messages[0].Attributes.ApproximateReceiveCount" --output text
```

The email of `youtube-clone-jobs-dlq` arrives within about 20 minutes: SQS can take 15 to publish the data of a queue that was not in use. **Wait for the email before you empty the DLQ.** If you empty it earlier, the alarm may never see the message, and no email arrives. After the email:

```bash
aws sqs purge-queue --region us-east-1 --queue-url $JOBS_DLQ
```

**3. DLQ of the results.** The same, with a message sent straight to it. Its email can take as long:

```bash
aws sqs send-message --region us-east-1 --queue-url $STATUS_DLQ --message-body "test-dlq" --query MessageId --output text
```

**Wait for the email** of `youtube-clone-status-dlq`, for the same reason. After it, empty the DLQ:

```bash
aws sqs purge-queue --region us-east-1 --queue-url $STATUS_DLQ
```

**4. A video that waits too long.** Send a message and leave it there. Do not read the queue or start a worker; you can switch your computer off:

```bash
aws sqs send-message --region us-east-1 --queue-url $JOBS --message-body "test-age" --query MessageId --output text
```

The email of `youtube-clone-jobs-age` arrives between 2 h and 2 h 20 min later. Then empty the queue. In a new terminal, set the variables again first:

```bash
aws sqs purge-queue --region us-east-1 --queue-url $JOBS
```

A few minutes later, the first command of this step shows the four alarms in `OK`. Their return to `OK` sends no email, except for the database one.

Finally, with the `jobs` queue empty, **resume the check**:

```bash
aws events enable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
```

### Step 15: Convert a video
Two things call the dispatcher: each new upload, and a check every 5 minutes that starts a worker if there are videos waiting. `infra/main` creates both, already active. The check costs about $0.01 a month.

If you created `infra/main` before they existed, empty the `jobs` queue (step 14), then plan and apply. The plan must show 5 to add, 0 to change and 0 to destroy.

**Test it.** You need the images of steps 8 and 13, and the API switched on (step 9). A 30 s video costs less than $0.01:

1. Upload a short MP4 with the page of section 5, "Upload check".
2. Follow it in the logs. The dispatcher shows `queued` and `Worker started`; the worker ends with `job_finished` and `TRANSCODE_COMPLETE`. A short video can take less than a minute, or a few minutes if the worker is slow to start:
   ```bash
   aws logs tail /aws/lambda/youtube-clone-dispatcher --region us-east-1 --since 15m
   aws logs tail /ecs/youtube-clone-worker --region us-east-1 --since 15m
   ```
3. The logs of the API (step 9) show `TRANSCODE_COMPLETE applied`.

**Pause and resume the check.** OpenTofu ignores this change. While it is paused, a conversion that is interrupted or cannot start is not tried again:

```bash
aws events disable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
aws events enable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
```

This shows `ENABLED` or `DISABLED`:

```bash
aws events describe-rule --region us-east-1 --name youtube-clone-dispatcher-schedule --query State --output text
```

**The deployment ends here for now.**

### Stop every conversion now
Use this if something costs more than it should. Keep the order: if you stop the workers first, the check can start another one.

The first three commands are the same in Bash and PowerShell. They pause the check, block the dispatcher, and switch the API off so that nobody gets a new upload permission:

```bash
aws events disable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
aws lambda put-function-concurrency --region us-east-1 --function-name youtube-clone-dispatcher --reserved-concurrent-executions 0
aws ecs update-service --region us-east-1 --cluster youtube-clone --service youtube-clone-api --desired-count 0
```

The second one also works in accounts with the minimum Lambda quota of 10. If it fails for another reason, continue: the permissions that were already signed can still start conversions, but for 15 minutes at most.

Then stop the workers. In Bash:

```bash
for TASK in $(aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family youtube-clone-worker --query "taskArns[]" --output text); do
  aws ecs stop-task --region us-east-1 --cluster youtube-clone --task "$TASK" --query "task.desiredStatus" --output text
done
```

In PowerShell:

```powershell
$tasks = aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family youtube-clone-worker --query "taskArns[]" --output json | ConvertFrom-Json
foreach ($task in $tasks) {
  aws ecs stop-task --region us-east-1 --cluster youtube-clone --task $task --query "task.desiredStatus" --output text
}
```

The videos that were waiting stay in the `jobs` queue for one day and are then deleted. To go back to normal, run these and switch the API on (step 9):

```bash
aws lambda delete-function-concurrency --region us-east-1 --function-name youtube-clone-dispatcher
aws events enable-rule --region us-east-1 --name youtube-clone-dispatcher-schedule
```

While the dispatcher is blocked, `tofu plan` shows a change in its reserved concurrency. Applying it removes the block.

### When an alert arrives
The emails include your account ID: do not publish them. An alarm sends **one email** when it starts. While it stays in `ALARM`, new failures send no other, so always leave the DLQ empty. An alarm in `OK` does not prove that it is.

If you find a message in a DLQ before its email, and the alarm is not in `ALARM` yet, wait for the email before you empty the DLQ or send the message back. Otherwise the alarm may never see it.

Set the DLQ of the email, `youtube-clone-jobs-dlq` or `youtube-clone-status-dlq`. In Bash:

```bash
DLQ=$(aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs-dlq --query QueueUrl --output text)
DLQ_ARN=$(aws sqs get-queue-attributes --region us-east-1 --queue-url $DLQ --attribute-names QueueArn --query Attributes.QueueArn --output text)
```

In PowerShell:

```powershell
$DLQ = aws sqs get-queue-url --region us-east-1 --queue-name youtube-clone-jobs-dlq --query QueueUrl --output text
$DLQ_ARN = aws sqs get-queue-attributes --region us-east-1 --queue-url $DLQ --attribute-names QueueArn --query Attributes.QueueArn --output text
```

The commands that the steps below mention, the same in both:

```bash
# See the messages. Reading them in the AWS console hides them for a moment, which can repeat the email
aws sqs receive-message --region us-east-1 --queue-url $DLQ --max-number-of-messages 10 --visibility-timeout 0 --wait-time-seconds 10 --query "Messages[].Body"

# Send back: returns every message to its original queue, with new attempts
aws sqs start-message-move-task --region us-east-1 --source-arn $DLQ_ARN

# Count
aws sqs get-queue-attributes --region us-east-1 --queue-url $DLQ --attribute-names ApproximateNumberOfMessages --query Attributes.ApproximateNumberOfMessages --output text

# Empty: deletes every message, with no way back
aws sqs purge-queue --region us-east-1 --queue-url $DLQ

# Is there a worker?
aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family youtube-clone-worker --query "taskArns[]" --output text

# Logs of the worker, the dispatcher and the API
aws logs tail /ecs/youtube-clone-worker --region us-east-1 --since 1d
aws logs tail /aws/lambda/youtube-clone-dispatcher --region us-east-1 --since 3h
aws logs tail /ecs/youtube-clone-api --region us-east-1 --since 1d
```

**`youtube-clone-jobs-dlq`: a video failed 3 times**
1. See the messages to know which video it is, and look for it in the logs of the worker, which last 7 days.
2. `sigterm_received` means that AWS took the Spot capacity back: there is nothing to fix. `failed` shows an error: fix its cause first.
3. Send the messages back **within 7 days of the upload**, because the uploaded file is deleted then. If a message is not a valid job, empty the DLQ instead.
4. Count: it must show 0.

**`youtube-clone-jobs-age`: a video has waited more than 2 hours.** The job is deleted 24 h after the upload, so you have about 22 h.
1. Check if there is a worker. If there is, and its logs show progress, it is only a long queue: do nothing.
2. If there is none, look at the logs of the dispatcher:
   * `Could not start the worker` for lack of capacity: wait, it tries again every 5 minutes. For permissions or a quota: fix it.
   * `Worker started` again and again: the worker dies when it starts. Check `worker_image_tag` and its logs.
   * Nothing: the 5-minute check is not running. See its state and resume it (step 15).

**`youtube-clone-status-dlq`: the API failed 5 times to process a result**
1. Look for the cause in the logs of the API, and fix it.
2. With the API and the database on, send the messages back. Do it soon: if the API had been off, those days are subtracted from the 14 that a message lasts.
3. Count: it must show 0.

### Remove everything
`tofu destroy` in `infra/main` deletes the application **and all its data**, including the database and every video, and stops its costs. Nothing can be recovered, so first copy whatever you want to keep. The `bootstrap` stack is meant to stay.

## 5. Values

### Values you provide
`terraform.tfvars` is never committed. Each stack has a `terraform.tfvars.example` to copy. Replace every `<...>` in it: OpenTofu rejects the ones you leave.

| Name | What it is for | Where you write it | Where you get it | Secret | Required |
|---|---|---|---|---|---|
| `budget_email` | Receives the cost alerts | `infra/bootstrap/terraform.tfvars` | Your email address | No, but private | Yes |
| `github_owner` | Owner of the repository that the CI roles trust | `infra/bootstrap/terraform.tfvars` | Step 1, same upper and lower case | No | Yes |
| `github_owner_id` | Its numeric ID, so a recycled name is not trusted | `infra/bootstrap/terraform.tfvars` | Step 1 | No | Yes |
| `github_repo` | Repository that the CI roles trust | `infra/bootstrap/terraform.tfvars` | Step 1, same upper and lower case | No | Yes |
| `github_repo_id` | Its numeric ID | `infra/bootstrap/terraform.tfvars` | Step 1 | No | Yes |
| `aws_account_id` | The only account where `main` can be applied; also part of the bucket names | `infra/main/terraform.tfvars` | Step 3 | No, but private | Yes |
| `firebase_project_id` | The API accepts only sign-ins from this project | `infra/main/terraform.tfvars` | Step 2 | No | Yes |
| `admin_firebase_uids` | Who is an administrator: Firebase UIDs separated by commas, without spaces | `infra/main/terraform.tfvars` | Firebase console, Authentication, Users. A user appears after signing in once, so use `none` until the web page exists | No, but private | Yes (`none` is valid) |
| `alert_email` | Receives the failure and extra cost alerts of the application | `infra/main/terraform.tfvars` | Your email address. Confirm the subscription from the email (step 7) | No, but private | Yes |
| `api_image_tag` | Which API image runs | `infra/main/terraform.tfvars` | Step 8. Use `none` until you have an image | No | Yes (`none` is valid) |
| `worker_image_tag` | Which worker image converts the videos | `infra/main/terraform.tfvars` | Step 13. Use `none` until you have an image | No | Yes (`none` is valid) |
| `aws_region` | AWS region | Do not set it, in either stack. The state and the network are fixed to `us-east-1` | Default: `us-east-1` | No | No |
| `bucket` | Where the state is stored | `-backend-config` option of `tofu init`, in both stacks | `youtube-clone-<account-id>` (step 4) | No, but private | Yes |
| `AWS_ACCOUNT_ID` | Lets the workflows build the names of the AWS roles | GitHub repository secret | Step 3 | No; stored as a secret so logs hide it | Yes, for GitHub Actions |

After changing `admin_firebase_uids`, apply and restart the API: it reads the list only when it starts.

### Variables of the API
On AWS, OpenTofu fills in all of them: **do not write them anywhere**. On your computer the `local` profile has defaults, and an environment variable with the same name replaces them.

| Name | What it is for | Value on AWS | Default on your computer | Secret | Required locally |
|---|---|---|---|---|---|
| `DB_URL` | Address of the database | Calculated | The database of `compose.yaml` | No | No |
| `DB_USERNAME` | Database user | Fixed in the code | `youtube_clone` | No | No |
| `DB_PASSWORD` | Database password | Generated by OpenTofu and stored only in SSM, as `/youtube-clone/db-password` | `local` | **Yes** (on AWS) | No |
| `AWS_REGION` | Region of the bucket and the queue | `aws_region` | `us-east-1` | No | No |
| `RAW_BUCKET` | Bucket for uploaded files | Calculated from `aws_account_id` | A placeholder | No | No |
| `PROCESSED_BUCKET` | Bucket for converted videos | Calculated from `aws_account_id` | A placeholder | No | No |
| `STATUS_QUEUE_URL` | Queue with the results of the conversions | Calculated from `aws_account_id` | The queue of `compose.yaml` | No | No |
| `FIREBASE_PROJECT_ID` | Project whose sign-ins are accepted | `firebase_project_id` | A placeholder that rejects every real sign-in | No | Only to test real sign-ins |
| `ADMIN_FIREBASE_UIDS` | Administrators | `admin_firebase_uids`, through SSM | Empty: nobody | No, but private | No |

### Variables of the dispatcher
OpenTofu fills in all of them: **do not write them anywhere**. The tests use their own values.

| Name | What it is for | Value on AWS | Secret |
|---|---|---|---|
| `ECS_CLUSTER` | Cluster where the worker runs | Fixed in the code | No |
| `WORKER_TASK_FAMILY` | Task definition of the worker | Fixed in the code | No |
| `WORKER_SUBNET_IDS` | Subnets of the worker, separated by commas | Calculated | No |
| `WORKER_SECURITY_GROUP_ID` | Security group of the worker | Calculated | No |
| `JOBS_QUEUE_URL` | Queue with the videos to convert | Calculated from `aws_account_id` | No |
| `STATUS_QUEUE_URL` | Queue that tells the API that a video was accepted | Calculated from `aws_account_id` | No |

### Variables of the worker
OpenTofu fills in all of them: **do not write them anywhere**. The local tests use their own values.

| Name | What it is for | Value on AWS | Secret |
|---|---|---|---|
| `AWS_DEFAULT_REGION` | Region of the buckets and queues | `aws_region` | No |
| `RAW_BUCKET` | Bucket with the uploaded files | Calculated from `aws_account_id` | No |
| `PROCESSED_BUCKET` | Bucket for the converted videos | Calculated from `aws_account_id` | No |
| `JOBS_QUEUE_URL` | Queue with the videos to convert | Calculated from `aws_account_id` | No |
| `STATUS_QUEUE_URL` | Queue that tells the API the result | Calculated from `aws_account_id` | No |

### Variables of the site
Copy `frontend/.env.example` to `frontend/.env`, which is never committed, replace or empty **every** `<...>`, and restart `npm run dev`. Without that file, everything is local and there is no sign-in.

The `VITE_*` values end up in the browser of every visitor: never write a secret in one. They must come from the same Firebase project as `FIREBASE_PROJECT_ID`; otherwise the API rejects the sign-in.

| Name | What it is for | Where you write it | Where you get it | Secret | Required |
|---|---|---|---|---|---|
| `VITE_FIREBASE_API_KEY` | Identifies the Firebase project | `frontend/.env` | `apiKey` of the web app (section 4, step 2) | No, public | To sign in, and for `npm run build` |
| `VITE_FIREBASE_AUTH_DOMAIN` | Address of the sign-in window | `frontend/.env` | `authDomain` of the same web app, without `https://` | No, public | To sign in, and for `npm run build` |
| `DEV_SITE_ORIGIN` | Only for development. Sends `/api` and `/videos` to your deployed site instead of your computer | `frontend/.env` | Output `site_url` (section 4, step 10), exactly as printed. Vite does not start with any other kind of address, because your sign-in token travels to it | No, but private | No |

### Upload check (optional)
`spikes/upload-check` is a local page that tests real uploads against the deployed API and the raw bucket: S3 must reject an upload permission that was changed and accept the original one. It needs all the steps of section 4, with the API switched on. The valid upload starts a real conversion (step 15).

Copy `spikes/upload-check/.env.example` to `spikes/upload-check/.env`, which is never committed, and fill it in. Both values come from the Firebase project of `firebase_project_id`: Project settings, General, Your apps. Register a web app if there is none.

| Name | What it is for | Where you write it | Where you get it | Secret | Required |
|---|---|---|---|---|---|
| `FIREBASE_API_KEY` | Identifies the Firebase project | `spikes/upload-check/.env` | `apiKey` of the web app | No | Only for this check |
| `FIREBASE_AUTH_DOMAIN` | Address of the sign-in window | `spikes/upload-check/.env` | `authDomain` of the web app | No | Only for this check |

In the Firebase console, `localhost` must be in Authentication, Settings, Authorized domains. Then, from the root of the repository, in Bash:

```bash
node spikes/upload-check/server.mjs "$(tofu -chdir=infra/main output -raw api_base_url)"
```

In PowerShell:

```powershell
$api = tofu -chdir=infra/main output -raw api_base_url
node spikes/upload-check/server.mjs $api
```

Open `http://localhost:5173`. Port `5173` must be free, because it is the only local address that the bucket accepts. Unless you are an administrator, each permission uses one of your 3 upload slots.

### Conversion test (optional)
`spikes/transcode` measures the conversion of a real video on AWS. It is a temporary stack that costs a few cents, needs step 7 of section 4 and is deleted at the end. Its steps are in `spikes/transcode/README.md`.

Copy `spikes/transcode/infra/terraform.tfvars.example` to `spikes/transcode/infra/terraform.tfvars`, which is never committed, and fill it in:

| Name | What it is for | Where you write it | Where you get it | Secret | Required |
|---|---|---|---|---|---|
| `aws_account_id` | The only account where the test can be applied; also part of its bucket name | `spikes/transcode/infra/terraform.tfvars` | Section 4, step 3 | No, but private | Only for this test |

## 6. Not available yet

These values do not exist in the code today. The task that creates each one moves it to section 5. Names marked "to be decided" are chosen in that task.

| Value | What it is for | Task |
|---|---|---|
| GitHub secrets or variables for deployments (to be decided) | CI/CD | T7.1, T7.1b, T7.2 |

## 7. Common problems

| Problem | Cause |
|---|---|
| `docker compose up` says that port `5434` or `9324` is already allocated or in use | Another program uses it. Close it, or change the port as shown below |
| The API says that port `8080` was already in use | The same. Close the other program, or start the API on another port as shown below |
| `npm run dev` says that port `5173` is already in use, or that it found another Vite process | Another terminal or program, such as the upload check, uses it. Close it. This port cannot change: it is the only local address that the bucket for uploads accepts |
| `npm run dev` says that `DEV_SITE_ORIGIN is not valid` | Fix or empty the value in `frontend/.env` (section 5) |
| `npm run dev` or `npm run build` says that a `VITE_FIREBASE_*` value is `missing or not valid` | Write both values in `frontend/.env`. Only `npm run dev` also accepts both empty (section 5) |
| You sign in on your computer and the site says "Tu sesión terminó" | The API does not accept your Firebase project. Start it with `FIREBASE_PROJECT_ID` of the same project as the site (section 3) |
| `/api` answers 502 on port `5173` | The API is not running on port `8080` (section 3) |
| `test-data` says `Nobody has signed in yet` | Sign in on the local site first (section 3) |
| `test-data` says `relation "users" does not exist` | The API creates the tables when it starts. Start it once (section 3) |
| `npm run dev` says `There is no sample video` | Only a warning: videos do not play until you create the sample (section 3) |
| The API says that a variable `is missing` | You started it without the `local` profile (section 3) |
| `Not authorized to perform sts:AssumeRoleWithWebIdentity` in GitHub Actions | The role does not trust your repository. Check the four `github_*` values, including upper and lower case, that the repository uses the subject format with IDs (step 1), and that the workflow runs from `main` |
| `tofu init` cannot find the bucket | Step 4 is missing, the name is different, or you are signed in to another account |
| The apply says that the role of the dispatcher cannot call `Publish` on SNS | The new permission was not active yet. Wait a minute, then plan and apply again |
| The apply says `Unable to validate the following destination configurations` | S3 did not see its new permission on the dispatcher yet. Wait a minute, then plan and apply again |
| `tofu` asks for a value on the screen | It is missing from `terraform.tfvars` |
| `tofu` in `infra/main` refuses the account | You are signed in to an account other than `aws_account_id` |
| The bootstrap apply says that a resource already exists | Import it (step 5) |
| The public address of the API answers 503 right after the apply that creates it | Normal during the first minutes, even with the API running. Wait and try again |
| The public address of the API answers with a 5xx error that has no `code` | The API is off or still starting (step 9). After 60 days without requests, AWS also pauses the connection between API Gateway and the API: the first requests fail for a few minutes while it comes back |
| The address of the site answers 404 | There is no `index.html` in the frontend bucket yet (step 10) |
| No alert email arrives | The subscription is not confirmed (step 11 shows how to check it), or the message is in the spam folder: Outlook can send the confirmation email there. AWS deletes an unconfirmed subscription after 48 hours: apply `infra/main` again to receive a new confirmation email |
| The public address answers 429 `Too Many Requests` | The request limit shared by all visitors was reached (`docs/architecture.md` §3). Wait a few seconds |

**Change a local port.** These examples use the next port. Do not commit the change to `backend/compose.yaml`.

* `8080`: add an option when you start the API. Its address is then `http://localhost:8081`, and the local site cannot reach it, because it always uses `8080`.
  ```bash
  ./mvnw spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.arguments=--server.port=8081
  ```
  ```powershell
  .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local" "-Dspring-boot.run.arguments=--server.port=8081"
  ```
* `5434`: in `backend/compose.yaml`, change `127.0.0.1:5434:5432` to `127.0.0.1:5435:5432`. Before starting the API, run `export DB_URL=jdbc:postgresql://localhost:5435/youtube_clone`.
* `9324`: in `backend/compose.yaml`, change `127.0.0.1:9324:9324` to `127.0.0.1:9325:9324`. Before starting the API, run `export STATUS_QUEUE_URL=http://localhost:9325/000000000000/status`.

In PowerShell, set a variable with `$env:NAME = "value"` instead of `export`.
