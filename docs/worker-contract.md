# Worker Contract (D5)

How an uploaded file becomes a playable video. Limits are in `limits-and-abuse.md` and video states in `data-model.md`.

The dispatcher and the worker are written in Python with `boto3`. The dispatcher is a zip Lambda; the worker is a container image.

## 1. Flow

```
Browser ──> S3 raw/{videoId}.mp4
              │ ObjectCreated
              ▼
        Dispatcher Lambda <── Schedule, every 5 min
              ├── PROCESSING_STARTED ──> SQS status ──> Backend
              ├── job ─────────────────> SQS jobs
              └── RunTask ─────────────> Worker (Fargate Spot, FFmpeg)
                                           ├── reads  <── SQS jobs, S3 raw
                                           ├── output ──> S3 processed videos/{videoId}/
                                           └── result ──> SQS status ──> Backend
```

The job message stays in the `jobs` queue until the worker finishes. That is what makes retries work: if the worker dies, SQS delivers the message again.

| Question | Answer |
|---|---|
| Who detects a dead worker? | SQS. The worker stops renewing the message, so it becomes visible again within 5 min |
| Who starts another one? | The dispatcher, on its 5 min schedule |
| Where are the 3 attempts counted? | SQS (`maxReceiveCount = 3`), then the message goes to the DLQ |

## 2. Dispatcher Lambda

It has two triggers.

**S3 event** (`ObjectCreated` on `raw/`):
1. Check the key and read the object's metadata. Log it and stop if the key is not `raw/{videoId}.mp4`, if either signed field is missing or not valid, or if `upload-deadline` is already past (compared with the current time, not the event's). The backend always signs both fields, so that file is not a valid upload.
2. Claim the video: write `claims/{videoId}` in the raw bucket with `If-None-Match: *`. The content is the `sequencer` of the S3 event.
3. If S3 answers 412, a claim already exists. Same `sequencer`: Lambda is retrying this event, so continue. Different one: the file was uploaded again, so stop.
4. Send `PROCESSING_STARTED` to the `status` queue, then the job message, then start a worker if needed. In this order, no video is converted without the backend having counted it.

`PROCESSING_STARTED` means the upload was accepted, even if the job still has to wait its turn. A video that stays `UPLOADING` past its deadline was therefore never accepted and never cost anything.

**Schedule** (every 5 min): if the `jobs` queue has visible messages, start a worker if needed. The S3 event does not check that number, because it can take a minute or more to count the message just sent.

**Start a worker if needed:** if no worker task is running or starting, call `RunTask` with one task, then wait up to 30 s until `ListTasks` shows it.

**If the worker cannot be started,** for lack of Spot capacity or any other ECS error, log the error and end well. The job stays in the queue and the next scheduled run tries again. Ending with an error would make Lambda repeat the S3 event and queue the same job again. The warning is the alarm on the age of the `jobs` queue (section 7).

**Any other failure** (configuration, S3, SQS or the code) ends with an error: Lambda retries it twice and then reports it to the `alerts` topic.

Only one worker runs at a time. This keeps the account within its Fargate Spot vCPU quota and bounds the cost. Two rules guarantee it:
* The function has a reserved concurrency of 1, so two events are never handled at once. The others wait up to 6 h in Lambda's own queue.
* It waits until ECS shows the new task, so the next run does not start another one.

A worker that is shutting down (120 s at most) can overlap with a new one, but it no longer converts.

Job message:
```json
{ "videoId": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11", "maxDurationSeconds": 900 }
```

### Signed metadata
The backend adds these fields to the presigned POST, and its policy requires their exact values:

| Field | Value |
|---|---|
| `x-amz-meta-upload-deadline` | Creation of the video + 2 h, in epoch seconds |
| `x-amz-meta-max-duration-seconds` | 900, or 3600 for the admin |

## 3. Worker

A container with FFmpeg. It processes one job at a time and exits when a 20 s long poll returns nothing.

For each job:
1. If `videos/{videoId}/master.m3u8` already exists, an earlier attempt finished: skip to step 6.
2. Download the file and validate it with ffprobe (section 4).
3. Convert it, read its real duration from the new 360p playlist and create the thumbnail (section 5).
4. Upload the segments, then both playlists and the thumbnail.
5. Upload `master.m3u8` **last**. Its presence means the output is complete.
6. Send `TRANSCODE_COMPLETE`, then delete the job message. Its duration always comes from the 360p playlist (section 4): the new one, or the one in S3 after step 1.

Rules:
* **Heartbeat.** The queue's visibility timeout is 5 min. The worker renews it every minute while it works. After 4 min without a successful renewal it kills FFmpeg and exits, before SQS gives the job to another worker.
* **Spot interruption.** On `SIGTERM`, kill FFmpeg at once (`SIGKILL`), make the message visible immediately and exit. FFmpeg gets no time to close, because its output is discarded; in spike 6 it had not closed 10 s after a `SIGTERM`. `stopTimeout` is 120 s. The next attempt starts from zero. Each interruption uses one of the 3 attempts.
* **Conversion timeout.** Twice the job's `maxDurationSeconds`, thumbnail included: 30 min, or 2 h for the admin. In spike 6 the slowest conversion of a 15 min video took 5.2 min. A 60 min admin video is projected at about 21 min.
* **Lifetime.** After 2 h the worker takes no new jobs, and after 5 h the process exits no matter what, so a stuck worker cannot run up costs indefinitely.
* **Clean up** local files after every job.

### What is retried

| Problem | Action |
|---|---|
| ffprobe rejects the file or takes more than 60 s | Send `TRANSCODE_ERROR`, delete the message. No retry |
| FFmpeg fails, exceeds the timeout or 6 GiB of memory, or leaves an incomplete output | Send `TRANSCODE_ERROR`, delete the message. No retry: the same file would fail again |
| Spot interruption, crash, S3 or SQS error, malformed job message | Leave the message in the queue and exit. SQS retries, up to 3 attempts, then DLQ and alarm |

The worker exits after these errors instead of taking the next job: if S3 or SQS fail, going on would use up the attempts of the other videos.

Exit codes: 0 empty queue or 2 h limit, 1 error, 124 5 h limit, 143 `SIGTERM`.

When a message reaches the DLQ nobody notifies the backend. Its cleanup job marks the video `STUCK` (`limits-and-abuse.md` §4).

## 4. Validation

* Read the file only as MP4 and only from local disk (`-f mov -protocol_whitelist file`). Otherwise a playlist disguised as a video could make FFmpeg request other addresses.
* It must have a video stream. The cover image of an audio file does not count. Audio is optional.
* The declared duration, which ffprobe reads from the file, must be greater than 0 and must not exceed `maxDurationSeconds` (1 s of tolerance). FFmpeg also receives `-t maxDurationSeconds`, in case the file declares a false duration.
* There is no limit of size or resolution here: S3 already limits the size of the upload (`limits-and-abuse.md` §1), and the timeout and memory limit of section 3 cover a huge resolution.

The declared duration is used only for this check. The reported `durationSeconds` is the real one: the sum of the segments of the 360p playlist, rounded up, at least 1 and never greater than `maxDurationSeconds`. A file that was cut and declares more than it has is published with its real duration.

## 5. Output

Keys in the processed bucket, served by CloudFront under the same path:

```
videos/{videoId}/master.m3u8
videos/{videoId}/360p/index.m3u8      videos/{videoId}/360p/seg_00000.ts ...
videos/{videoId}/720p/index.m3u8      videos/{videoId}/720p/seg_00000.ts ...
videos/{videoId}/thumbnail.jpg
```

| | 360p | 720p |
|---|---|---|
| Fits inside | 640×360 | 1280×720 |
| Maximum video bitrate | 800 kbit/s | 2800 kbit/s |

Both: H.264, AAC 128 kbit/s, 6 s segments, at most 30 fps, original aspect ratio. Vertical videos keep their shape. Smaller videos are enlarged, to keep the output always the same.

Thumbnail: JPEG that fits inside 640×360, taken at 10% of the real duration (section 4).

| File | `Content-Type` |
|---|---|
| `.m3u8` | `application/vnd.apple.mpegurl` |
| `.ts` | `video/mp2t` |
| `.jpg` | `image/jpeg` |

All use `Cache-Control: public, max-age=3600`. After a video is deleted or rejected, CloudFront can keep serving it for up to 1 h to someone who has its URL. This avoids cache invalidations and the permission they need.

### Reference command
Tested with FFmpeg 7.1, the version of the worker image, on horizontal, vertical and silent videos. `0:V:0` is the first video that is not a cover image.

```bash
ffmpeg -nostdin -v error -y -protocol_whitelist file -f mov -i "$IN" -t "$MAX" \
  -filter_complex "[0:V:0]fps='min(30,source_fps)',split=2[a][b];\
[a]scale=640:360:force_original_aspect_ratio=decrease:force_divisible_by=2,format=yuv420p[v360];\
[b]scale=1280:720:force_original_aspect_ratio=decrease:force_divisible_by=2,format=yuv420p[v720]" \
  -map "[v360]" -map 0:a:0 -map "[v720]" -map 0:a:0 \
  -c:v libx264 -preset veryfast -crf 23 \
  -maxrate:v:0 800k -bufsize:v:0 1600k -maxrate:v:1 2800k -bufsize:v:1 5600k \
  -force_key_frames "expr:gte(t,n_forced*6)" -c:a aac -b:a 128k -ac 2 \
  -f hls -hls_time 6 -hls_playlist_type vod \
  -hls_segment_filename "$OUT/%v/seg_%05d.ts" -master_pl_name master.m3u8 \
  -var_stream_map "v:0,a:0,name:360p v:1,a:1,name:720p" "$OUT/%v/index.m3u8"
```

Without audio: remove both `-map 0:a:0` and use `-var_stream_map "v:0,name:360p v:1,name:720p"`.

## 6. Status messages

Sent to the `status` queue, which the backend consumes. The dispatcher sends `PROCESSING_STARTED`; the worker sends the other two.

```json
{ "type": "PROCESSING_STARTED", "videoId": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11" }
```
```json
{ "type": "TRANSCODE_COMPLETE", "videoId": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11", "durationSeconds": 612 }
```
```json
{ "type": "TRANSCODE_ERROR", "videoId": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11", "reason": "TOO_LONG" }
```

`reason` is `TOO_LONG`, `INVALID_VIDEO` or `TRANSCODE_FAILED`, and becomes `videos.failure_reason`. FFmpeg's own output goes only to the logs, at most 4,000 bytes per run.

Messages can arrive repeated or out of order; the state rules in `data-model.md` §4 handle both. If `TRANSCODE_COMPLETE` arrives for a deleted or rejected video, the backend deletes its converted files again.

## 7. AWS resources

| Resource | Configuration |
|---|---|
| Queue `jobs` | Visibility 5 min, `maxReceiveCount` 3, DLQ with alarm. Keeps messages 1 day: after 24 h the backend has already marked the video `STUCK`. Alarm when the oldest message is more than 2 h old, which covers a worker that cannot start or dies before reading the queue |
| Dispatcher | Python 3.13, 256 MB, 60 s, reserved concurrency 1 |
| Queue `status` | DLQ with alarm. Only the dispatcher and the worker can write, through their IAM roles |
| Raw bucket | `raw/` and `claims/` expire after 7 days; events only for `raw/` |
| Worker task | Fargate Spot, 4 vCPU and 8 GB, with the 20 GiB of disk that Fargate includes. A 60 min and 5 GB admin video is projected to need about 8 GB of disk |
| Schedule | EventBridge **rule** with `rate(5 minutes)`, not EventBridge Scheduler: a rule needs no extra role |

Permissions, nothing else:

| Role | Allowed |
|---|---|
| Dispatcher | Read `raw/*`; read and write `claims/*`; send to `jobs` and read its attributes; send to `status`; `ecs:ListTasks`; `ecs:RunTask` on the worker task definition; `iam:PassRole` on the two worker roles; `logs:CreateLogStream` and `logs:PutLogEvents` on its own log group; `sns:Publish` on the `alerts` topic, its OnFailure destination (arch §5.2 step 2) |
| Worker task | Read `raw/*`; read and write `videos/*` and list the processed bucket; receive, delete and change visibility in `jobs`; send to `status` |
| Worker execution role | Pull the worker image from its ECR repository (`ecr:GetAuthorizationToken`, `ecr:BatchGetImage`, `ecr:GetDownloadUrlForLayer`); `logs:CreateLogStream` and `logs:PutLogEvents` on the worker log group. The worker writes its logs to stdout and stderr, and ECS sends them to CloudWatch with this role, so the task role needs no log permissions |

The log groups are created by OpenTofu with 7-day retention (arch §7), so neither role needs `logs:CreateLogGroup`.

The worker opens files uploaded by strangers. It has no database access, no secrets and no inbound ports, and it runs as a non-root user.

## 8. Acceptance tests

1. A normal video ends `READY` and plays in both qualities.
2. Vertical, silent, too long and corrupt files give the expected result.
3. Uploading twice with the same permission produces one conversion.
4. An object with a past `upload-deadline` is ignored.
5. Stopping the task in the middle of a conversion leads to a second attempt that ends `READY`.
6. A message that fails 3 times lands in the DLQ and the alert email arrives.

**Spike 6** measured conversion time, memory, cost and output size with a 15 min video, and projected the admin maximum. Results and limitations: `spikes/transcode/README.md`. It tested only part of test 5: a stopped conversion leaves no output, and a second run started by hand finishes. The retry through SQS is still to be verified, at the end of Phase 5.
