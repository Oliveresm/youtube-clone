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

Five tasks with `veryfast` and FFmpeg 7.1.6, one at a time, on 2026-12-29. The first converts the 30 s clip; the others use the test video.

| Test | Size | Download | Conversion | Upload | Billed time | Estimated cost | FFmpeg memory | Result |
|---|---|---|---|---|---|---|---|---|
| `smoke` | 2 vCPU, 4 GB | 0.3 s | 10.6 s | 0.2 s | 32 s | $0.0006 | 269 MiB | Finished |
| `full-2vcpu` | 2 vCPU, 4 GB | 3.0 s | 591.2 s (9.9 min) | 1.9 s | 635 s | $0.0063 | 299 MiB | Finished |
| `full-4vcpu` | 4 vCPU, 8 GB | 2.9 s | 308.3 s (5.1 min) | 1.8 s | 335 s | $0.0061 | 343 MiB | Finished |
| `retry`, first run | 4 vCPU, 8 GB | 15.9 s | Stopped after 139 s | None | 196 s | $0.0036 | Not measured | Exit code 143 |
| `retry`, second run | 4 vCPU, 8 GB | 2.8 s | 313.6 s (5.2 min) | 1.9 s | 372 s | $0.0068 | 342 MiB | Finished |

* **Cost:** calculated by `run.ps1` from the billed time and the prices at its top (vCPU, memory and public IPv4). It is not taken from the AWS bill and does not include S3 or ECR. Spot prices change.
* **Billed time** includes the image download, 5 to 37 s, which explains most of the cost difference between the two full 4 vCPU runs.
* **Memory:** the Python script used up to 124 MiB more.
* **Output** of a full 4 vCPU run: 255 MB in 302 files, 28% of the original. 360p takes 74 MB (666 kbit/s) and 720p takes 181 MB (1,626 kbit/s), with audio.
* **Playback:** the output of the second `retry` run was watched in the viewer and looks right.

**Decision:** 4 vCPU and 8 GB. It converts in 47% less time than 2 vCPU for almost the same cost. Memory is not the reason: 8 GB is the minimum that Fargate allows with 4 vCPU.

**Time limit:** the slowest full conversion with 4 vCPU took 5.2 min, less than 10, so the rule above keeps twice the maximum duration.

### Interruption

`stop-task` stopped the first `retry` run in the middle of the conversion. It had uploaded nothing, so there was no `master.m3u8`. The second run, started by hand, repeated the work from zero and finished.

FFmpeg did not close within 10 s of receiving SIGTERM, and the script had to kill it. **Decision:** the final worker kills FFmpeg immediately, because the output of an interrupted conversion is discarded anyway.

### Projection for admin videos

Not measured. It scales the slowest values of the 4 vCPU runs to the admin maximum, 60 min and 5 GB (5,368,709,120 bytes in the backend), for a 1080p, 30 fps video.

| | Projection | Limit | Fits |
|---|---|---|---|
| Conversion | About 21 min | 120 min (twice the maximum duration) | Yes, 5.7 times over |
| Whole task, with download and upload | About 24 min | 5 h (maximum life of the worker) | Yes |
| Disk | About 7.8 GB: 5.4 original, 1.0 output, 1.4 already in use when the task starts | 21.5 GB (the 20 GiB that Fargate includes) | Yes |
| Cost | About $0.03 | None | |

* If the output reached the maximum bitrate of both qualities for the whole video, it would take about 1.7 GB and the disk 8.5 GB. It still fits.
* A 5 GB video of 60 min has about 12 Mbit/s, against 8.1 in the test, so decoding it takes somewhat longer. A 4K or 60 fps original also takes longer. The time limit has room for that, but how much longer was not measured.

### Limitations

* The test video is a 720p video enlarged to 1080p (see "Test video"). Original recordings can take longer and produce larger files.
* There is one full run with 2 vCPU and two with 4 vCPU. Fargate also assigns different processors: the tasks ran on AMD and Intel models.
* `stop-task` is not a real Spot interruption. It also sends SIGTERM, but AWS did not reclaim the capacity.
* The retry through SQS was not tested, because the spike has no queue. Acceptance test 5 of `docs/worker-contract.md` §8 covers it at the end of Phase 5.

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
