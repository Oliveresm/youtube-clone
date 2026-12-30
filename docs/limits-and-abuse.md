# Limits and Abuse Protection (D6)

Owns every product limit and the rules that keep AWS spending bounded. Table definitions are in `data-model.md`; HTTP shapes are in `api-contract.md`.

## 1. Limits

| Limit | Value | Enforced by |
|---|---|---|
| Uploads per account | 3, for the account's lifetime | Backend, `users.upload_slots_used` |
| Uploads in progress per account | 1 (only `UPLOADING` counts; a new upload can start while the previous one is `PROCESSING`) | Unique partial index on `videos` |
| Video duration | 15 min | Browser warns before uploading; the worker (ffprobe) rejects |
| File size | 1 GB | S3, `content-length-range` in the presigned POST |
| Global processing, per day | 120 min | Backend, `processing_usage` |
| Global processing, per month | 600 min | Backend, `processing_usage` |
| Comments per account | 1 every 30 s and 50 per rolling 24 h | Backend (Phase 8) |

All values are application configuration, not constants in code. Days and months are UTC (the daily counter resets at 18:00 in Mexico City).

Every upload reserves 15 min, so the global brake allows at most 8 simultaneous reservations per day and 40 maximum-length videos per month. Shorter videos return the difference (section 4).

## 2. Who can upload

An upload request is accepted only if all of these hold, checked in this order:

| Check | Failure |
|---|---|
| Valid Firebase token | 401 `UNAUTHENTICATED` |
| Google sign-in with `email_verified = true` | 403 `EMAIL_NOT_VERIFIED` |
| `app_settings.uploads_enabled` is true | 503 `UPLOADS_DISABLED` |
| `users.can_upload` is true | 403 `UPLOAD_NOT_ALLOWED` |
| Declared duration and size are within the limits | 422 `VIDEO_TOO_LONG`, `FILE_TOO_LARGE` |
| No other upload in progress | 409 `UPLOAD_IN_PROGRESS` |
| An upload slot is left | 429 `UPLOAD_SLOTS_EXHAUSTED` |
| The daily and monthly brakes have 15 min left | 429 `DEMO_LIMIT_REACHED` |

* `uploads_enabled` is the emergency switch. The admin changes it at runtime, without a deployment.
* `can_upload` defaults to true. The admin sets it to false to block one account.

**Known limit.** One person can own several Google accounts. Slots only slow that person down; the global brake is what bounds the cost.

### Admin
* An account is admin when its Firebase UID (`sub`) is in the configured list. The list lives in SSM Parameter Store and reaches the backend as an environment variable. It is never committed or stored in the database. How to set it: `setup.md` §5.
* The admin is exempt from slots, the one-upload-at-a-time rule, the global brake, `uploads_enabled`, `can_upload`, moderation and comment limits. Admin uploads reserve 0 seconds and do not touch the counters.
* Technical ceilings still apply to the admin: 60 min and 5 GB per video (5 GB is the S3 maximum for a single POST).

## 3. Reservation

It happens when the upload permission is signed, in one database transaction. The permission is signed first, so a failed signature reserves nothing. Each step is a conditional `UPDATE`: if it changes 0 rows, the limit is reached and the whole transaction rolls back. This is what stops simultaneous requests from exceeding a limit.

```sql
-- 0. Lock the user, then check can_upload and "no other upload in progress" again
SELECT can_upload FROM users WHERE id = :user_id FOR NO KEY UPDATE;

-- 1. Take a slot
UPDATE users SET upload_slots_used = upload_slots_used + 1
 WHERE id = :user_id AND can_upload AND upload_slots_used < :max_slots;

-- 2. Make sure today's and this month's counters exist
INSERT INTO processing_usage (period_type, period_start)
VALUES ('DAY', :day), ('MONTH', :month) ON CONFLICT DO NOTHING;

-- 3. Reserve time in both counters (900 = 15 min)
UPDATE processing_usage SET used_seconds = used_seconds + 900
 WHERE period_type = 'DAY' AND period_start = :day AND used_seconds + 900 <= :day_limit;
UPDATE processing_usage SET used_seconds = used_seconds + 900
 WHERE period_type = 'MONTH' AND period_start = :month AND used_seconds + 900 <= :month_limit;

-- 4. Create the video
INSERT INTO videos (id, owner_id, title, description, reserved_seconds, reserved_on)
VALUES (:video_id, :user_id, :title, :description, 900, :day);
```

**Lock order, always:** video, user, day counter, month counter. Keeping it the same everywhere avoids deadlocks.

**An upload in progress is checked twice:** before any lock, so the request does not wait for an open settlement, and again with the user locked. Without the second check, a request that passed the first one before another upload was created could reach the insert while that upload is being settled: the insert would wait for the settlement on the unique index, and the settlement would wait for the user.

Three different times apply to an upload, all counted from the creation of the video except the first:

| Time | Value | Meaning |
|---|---|---|
| Permission expiry | 15 min after signing | S3 accepts the start of an upload until then |
| Retry window | 1 h | The owner can request a new permission for the **same** video, without using another slot |
| Upload deadline | 2 h | The object must be in S3 by then; this is the signed value of section 5.2, and it does not change when a new permission is issued |

A new permission also requires `uploads_enabled` and `can_upload` (the admin is exempt), so the emergency switch stops every new permission. Permissions that were already signed still work in S3 until they expire, 15 min at most, because S3 does not ask the backend.

There is no "cancel upload" action: a cancelled permission would still work in S3 and would produce a conversion nobody counted.

## 4. Settlement

Each reservation is settled exactly once: lock the video row, and act only if `charged_seconds IS NULL`. Returned time goes back to the counters of `reserved_on`, even if the day or month has changed.

| Outcome | Time charged | Slot |
|---|---|---|
| Upload never completed, or completed after its deadline (`UPLOAD_EXPIRED`) | 0 | **Released** |
| Rejected by ffprobe (too long or not a valid video) | 0 | Kept |
| Conversion failed or got stuck | All the reserved time (`reserved_seconds`: 15 min, or 0 for the admin) | Kept |
| `READY` | Reported duration, never more than what was reserved | Kept |
| Deleted by its owner later | No change | Kept |

If a video marked `FAILED` later completes, it becomes `READY` but is not settled again.

A video that reserved 0 seconds (admin) took no slot and no time, so its settlement only sets `charged_seconds` to 0: it releases no slot and does not touch the counters, which may not even exist.

### Cleanup job
Runs every 10 min in the backend, the first time 10 min after it starts, so that pending messages are read first.
* `UPLOADING` past its upload deadline (section 3) plus 10 min: mark `FAILED` / `UPLOAD_EXPIRED` and release the slot. A video leaves `UPLOADING` as soon as its file is accepted, so there is no need to look in S3.
* `PROCESSING` for more than 24 h, measured from `processing_started_at`: mark `FAILED` / `STUCK`. The margin is wide because this time includes waiting for other videos and up to 3 attempts; the DLQ alarm warns the admin much earlier.

The 10 min are a fixed wait: the job does not check that the `status` queue is empty. It can act before a pending result if the backend cannot read SQS during that time, or if the message fails 5 times and goes to the DLQ. **Accepted**, because no converted video is lost while its message exists:
* A later `TRANSCODE_COMPLETE` makes the video `READY`, but the settlement stays: all the time charged after `STUCK`, or no time charged and the slot released after `UPLOAD_EXPIRED`.
* A later `TRANSCODE_ERROR` is ignored: the video keeps the reason and the settlement of the cleanup job.

## 5. Requirements for the worker pipeline (D5)

The backend signs the permission, but S3 events start the conversion without asking the backend. `worker-contract.md` §2 and §3 close these gaps; without them the global brake can be bypassed:

1. **One conversion per video.** The same permission can be used to upload repeatedly during its 15 min. Repeated events for one `videoId` must not start more conversions.
2. **Late uploads are ignored.** A very slow upload could finish after its slot was released. The permission carries a signed upload deadline; objects that arrive after it are not converted.
3. **Duration limit per video.** The permission carries a signed maximum duration (15 min, or 60 for the admin), so the worker needs no database access.

Points 2 and 3 use fixed `x-amz-meta-*` fields in the POST policy, which the browser cannot change. The backend tests check that the signed policy contains these fields with their exact values, and `spikes/upload-check` confirmed that the real S3 rejects a POST that omits or changes them.

## 6. Moderation

* A video from a non-admin account starts as `PENDING`. It is public only when it is `READY` **and** `APPROVED`.
* While `PENDING`, only its owner and the admin see it in the application.
* The admin approves or rejects. Rejecting deletes the converted files from S3 and does not return the slot.
* Rejection is final, because the files no longer exist.
* Editing the title or description does not change the moderation status.
* Comments are published immediately. The admin can delete any of them.

## 7. Comments (Phase 8)

* Only on public videos, 1 to 1000 characters, plain text.
* Lock the user's row, then check the time of the last comment and the count of the last 24 h. Deleted comments still count.
* Over the limit: 429 `COMMENT_RATE_LIMITED` with a `Retry-After` header.

## 8. What these limits do not cover

They bound conversion cost only. RDS, the API task and its public IP cost the same with or without visitors, and the bootstrap budget alert covers the account's total spending.
