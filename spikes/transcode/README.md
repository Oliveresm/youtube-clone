# Spike 6: FFmpeg on Fargate Spot

Converts a real 15-minute video with 2 and 4 vCPU to choose the size of the worker task, its time limit and the FFmpeg settings (`docs/worker-contract.md` §8). It is an experiment, not the worker.

The commands are for PowerShell, from the root of the repository.

## Results

### Test video

1920×1080, H.264, 29.97 fps, 14 min 50 s, 906 MB (8.1 Mbit/s), with audio.

**Limitation:** it is not an original 1080p recording. It is a 720p video enlarged to 1080p with light noise added. The worker decodes a real 1080p file, but its fine detail is not that of a camera, so other videos can take longer and produce larger files. It is also not a 60 fps video. The time limit of the worker must leave extra margin for this, not just cover the measured time.

### Presets, on a local computer

60 s of the test video, with 4 CPU threads of a laptop (i7-12650H) and FFmpeg 7.1.6, one container at a time. The time is the median of three rounds in different order. SSIM compares each quality with the original scaled to the same size (1 is identical).

| Preset | Conversion | Range | 360p | 720p | Total | SSIM 360p | SSIM 720p | FFmpeg memory |
|---|---|---|---|---|---|---|---|---|
| `superfast` | 10.9 s | 9.6 to 13.4 s | 7.4 MB | 20.1 MB | 27.5 MB | 0.9672 | 0.9781 | 313 MiB |
| `veryfast` | 15.3 s | 14.3 to 15.9 s | 5.3 MB | 12.8 MB | 18.0 MB | 0.9664 | 0.9770 | 337 MiB |
| `faster` | 20.0 s | 19.6 to 24.5 s | 5.5 MB | 14.2 MB | 19.7 MB | 0.9714 | 0.9797 | 380 MiB |

The laptop had other programs open, so use the times only to compare presets. They do not predict Fargate.

**Decision:** keep `veryfast`. `superfast` is 28% faster, but its files are 52% larger with almost the same quality. `faster` takes 31% longer and its files are 9% larger, for a small gain in quality.

### Time limit rule

**Decision,** with the extra margin that the test video needs. It uses the slowest full conversion of the chosen task size:

* 10 min or less: keep the current limit, twice the maximum duration of the video (30 min for a 15-minute video).
* More than 10 min: three times the measured time.

### Fargate Spot

Pending.

## What it creates on AWS

`infra/` is a separate stack with **local state**. Everything it creates is temporary and is named `youtube-clone-spike6*`: a bucket, an ECR repository, a log group, a security group, two roles and two task definitions. It has no service, so nothing starts a task again.

It only reads the VPC, the public subnets and the cluster of `infra/main`, which must be applied. The API and the database can stay switched off.

Do not delete `infra/terraform.tfstate` before the cleanup: without it, `tofu destroy` does not know what to delete.

## 1. Local test

It costs nothing and does not call AWS. Create a 30 s clip and convert it:

```powershell
New-Item -ItemType Directory -Force spikes/transcode/media, spikes/transcode/results | Out-Null
docker build --platform linux/amd64 -t spike6 spikes/transcode
docker run --rm --user root --entrypoint ffmpeg -v "${PWD}/spikes/transcode/media:/media" spike6 -v error -y -f lavfi -i testsrc2=size=1920x1080:rate=30 -f lavfi -i sine=frequency=440 -t 30 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac /media/clip.mp4
docker run --rm --cpuset-cpus 0-1 --memory 4g -v "${PWD}/spikes/transcode/media:/media:ro" -v "${PWD}/spikes/transcode/results:/results" spike6 --input clip.mp4 --name local
```

## 2. Create

The Fargate Spot quota must be at least 4 vCPU, or 4.5 with the API switched on:

```powershell
aws service-quotas get-service-quota --region us-east-1 --service-code fargate --quota-code L-36FBB829 --query Quota.Value
```

Copy the example and write your account ID in `terraform.tfvars` (`docs/setup.md` §5):

```powershell
Copy-Item spikes/transcode/infra/terraform.tfvars.example spikes/transcode/infra/terraform.tfvars
```

```powershell
tofu "-chdir=spikes/transcode/infra" init
tofu "-chdir=spikes/transcode/infra" plan "-out=spike.tfplan"
tofu "-chdir=spikes/transcode/infra" apply spike.tfplan
```

Use that name for the saved plan: Git ignores `*.tfplan`.

## 3. Upload the image and the videos

`media/video.mp4` is your own test video: 1080p, almost 15 min and never longer. An original recording with movement gives the most realistic times. Files in the bucket expire after a day, so run all the tests in one session.

```powershell
$repo = tofu "-chdir=spikes/transcode/infra" output -raw repository_url
$bucket = tofu "-chdir=spikes/transcode/infra" output -raw bucket
$registry = $repo.Split("/")[0]

# With cmd, because PowerShell 5.1 can change the password when it passes it on
cmd /c "aws ecr get-login-password --region us-east-1 | docker login --username AWS --password-stdin $registry"
docker build --platform linux/amd64 -t "${repo}:spike6" spikes/transcode
docker push "${repo}:spike6"

aws s3 cp spikes/transcode/media/clip.mp4 "s3://$bucket/input/clip.mp4"
aws s3 cp spikes/transcode/media/video.mp4 "s3://$bucket/input/video.mp4"
```

## 4. Run the tests, one at a time

First check the prices at the top of `run.ps1` against the [Fargate](https://aws.amazon.com/fargate/pricing/) and [VPC](https://aws.amazon.com/vpc/pricing/) pages.

```powershell
.\spikes\transcode\run.ps1 -Size 2vcpu -File clip.mp4 -Name smoke
.\spikes\transcode\run.ps1 -Size 2vcpu -File video.mp4 -Name full-2vcpu
.\spikes\transcode\run.ps1 -Size 4vcpu -File video.mp4 -Name full-4vcpu
```

Interruption: use the chosen size, and half of the conversion time it needed. The listing must not show `master.m3u8`. The last command repeats the work from zero.

```powershell
.\spikes\transcode\run.ps1 -Size 4vcpu -File video.mp4 -Name retry -StopAfterMinutes 3
aws s3 ls "s3://$bucket/output/retry/" --recursive
.\spikes\transcode\run.ps1 -Size 4vcpu -File video.mp4 -Name retry
```

Exit codes: 0 finished, 1 failed, 124 out of time, 143 stopped by SIGTERM, 137 killed by force.

A task cannot run forever: FFmpeg stops after 45 min, the script after 55, and `run.ps1` stops the task after 65 or with Ctrl+C. If you close the window, only the first two apply.

`results/` keeps the raw data of each task. It contains the account ID and Git ignores it.

## 5. Watch the result

```powershell
aws s3 sync "s3://$bucket/output/retry" spikes/transcode/results/retry
docker run --rm -p 127.0.0.1:8090:8090 -v "${PWD}/spikes/transcode:/site:ro" python:3.13-slim-trixie python -m http.server 8090 --directory /site
```

Open `http://localhost:8090/viewer.html` and check both qualities.

## 6. Delete everything

```powershell
# 1. Stop any task of the spike
foreach ($size in "2vcpu", "4vcpu") {
  $tasks = aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family "youtube-clone-spike6-$size" --query "taskArns[]" --output json | ConvertFrom-Json
  foreach ($task in $tasks) {
    aws ecs stop-task --region us-east-1 --cluster youtube-clone --task $task --query "task.desiredStatus" --output text
    aws ecs wait tasks-stopped --region us-east-1 --cluster youtube-clone --tasks $task
  }
}

# 2. Delete the stack, with the content of the bucket and of the repository
tofu "-chdir=spikes/transcode/infra" destroy

# 3. Destroy only deactivates the task definitions, which are free. This deletes them
foreach ($size in "2vcpu", "4vcpu") {
  $definitions = aws ecs list-task-definitions --region us-east-1 --status INACTIVE --family-prefix "youtube-clone-spike6-$size" --query "taskDefinitionArns[]" --output json | ConvertFrom-Json
  foreach ($definition in $definitions) {
    aws ecs delete-task-definitions --region us-east-1 --task-definitions $definition --query "failures" --output text
  }
}
```

Check that nothing is left. Every command must show nothing:

```powershell
tofu "-chdir=spikes/transcode/infra" state list
aws s3api list-buckets --query "Buckets[?contains(Name,'spike6')].Name" --output text
aws ecr describe-repositories --region us-east-1 --query "repositories[?contains(repositoryName,'spike6')].repositoryName" --output text
aws iam list-roles --query "Roles[?contains(RoleName,'spike6')].RoleName" --output text
aws logs describe-log-groups --region us-east-1 --log-group-name-prefix "/ecs/youtube-clone-spike6" --query "logGroups[].logGroupName" --output text
aws ec2 describe-security-groups --region us-east-1 --filters "Name=group-name,Values=youtube-clone-spike6*" --query "SecurityGroups[].GroupId" --output text
foreach ($size in "2vcpu", "4vcpu") {
  aws ecs list-tasks --region us-east-1 --cluster youtube-clone --family "youtube-clone-spike6-$size" --query "taskArns[]" --output text
  foreach ($status in "ACTIVE", "INACTIVE") {
    aws ecs list-task-definitions --region us-east-1 --status $status --family-prefix "youtube-clone-spike6-$size" --query "taskDefinitionArns[]" --output text
  }
}
```
