# API Contract (D1)

HTTP contract between the frontend and the backend. Limits and their reasons are in `limits-and-abuse.md`; tables and states are in `data-model.md`.

## 1. Conventions

* Base path: `/api`, same domain as the site. JSON in `camelCase`, dates in ISO 8601 UTC, ids are UUIDs.
* **Auth.** `Authorization: Bearer <Firebase ID token>`. Access levels: **Public** (no token needed), **User** (Google account with verified email), **Owner** (the user who uploaded the video) and **Admin**.
* A public endpoint also accepts a token. An expired or invalid token returns 401 even there, so the frontend refreshes it or leaves it out. A valid token of an account that is not Google or has no verified email is treated there as no token; 403 `EMAIL_NOT_VERIFIED` appears only on endpoints that need a user.
* A video the caller is not allowed to see returns 404, never 403, so its existence is not revealed. Changing someone else's **public** video returns 403. The admin can see every video that is not deleted, so an owner-only action on someone else's video returns them 403 in any state.
* **Pagination.** `?limit=` (default 20, maximum 50) and `?cursor=`. Responses are `{ "items": [], "nextCursor": null }`. The cursor is opaque; `null` means there are no more pages. A `limit` outside 1 to 50 or an invalid cursor returns 400 `VALIDATION_FAILED`.

### Errors
`application/problem+json` (Spring's `ProblemDetail`) plus a stable `code`. The frontend decides by `code`, never by the text.

```json
{
  "type": "about:blank",
  "title": "Too Many Requests",
  "status": 429,
  "detail": "The demo has reached its upload limit. Try again later.",
  "code": "DEMO_LIMIT_REACHED"
}
```

Validation errors use 400 `VALIDATION_FAILED` and add `"fieldErrors": { "title": "must not be blank" }`.

| Status | Codes |
|---|---|
| 400 | `VALIDATION_FAILED` |
| 401 | `UNAUTHENTICATED` |
| 403 | `FORBIDDEN`, `EMAIL_NOT_VERIFIED`, `UPLOAD_NOT_ALLOWED` |
| 404 | `NOT_FOUND` |
| 409 | `UPLOAD_IN_PROGRESS`, `UPLOAD_WINDOW_CLOSED`, `VIDEO_NOT_FINISHED`, `VIDEO_NOT_READY`, `MODERATION_FINAL` |
| 422 | `VIDEO_TOO_LONG`, `FILE_TOO_LARGE` |
| 429 | `UPLOAD_SLOTS_EXHAUSTED`, `DEMO_LIMIT_REACHED`, `COMMENT_RATE_LIMITED` |
| 503 | `UPLOADS_DISABLED` |

API Gateway can also answer by itself, without this format and without a `code`: 429 when the whole site exceeds the request limit (`architecture.md` §3), and 5xx while the API is off or starting. The frontend treats them as an unknown error.

CloudFront must pass these responses through unchanged: no custom error pages that would replace a 403 or 404 from `/api/*`.

## 2. Endpoints

| Method and path | Access | Purpose |
|---|---|---|
| `GET /videos` | Public | Public videos, newest first |
| `GET /videos/{id}` | Public | One video |
| `POST /videos/{id}/views` | Public | Register a view |
| `GET /me` | User | Profile and remaining uploads |
| `GET /me/videos` | User | Own videos in any state |
| `POST /videos` | User | Reserve a slot and get the upload permission |
| `POST /videos/{id}/upload-permission` | Owner | New permission for an unfinished upload |
| `PATCH /videos/{id}` | Owner | Edit title or description |
| `DELETE /videos/{id}` | Owner, Admin | Delete a video |
| `GET /admin/videos` | Admin | Moderation queue |
| `PUT /admin/videos/{id}/moderation` | Admin | Approve or reject |
| `PUT /admin/users/{id}/can-upload` | Admin | Block or unblock uploads for an account |
| `GET /admin/settings`, `PUT /admin/settings` | Admin | Read or change `uploadsEnabled` |

Phase 8 endpoints are in section 7.

## 3. Video object

Lists and single reads return the same shape:

```json
{
  "id": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11",
  "title": "Mi primer video",
  "description": "",
  "durationSeconds": 612,
  "viewCount": 42,
  "createdAt": "2026-12-23T18:00:00Z",
  "owner": { "id": "0b9c1f0e-55c4-4a55-8a53-6c1f7f2f7b10", "displayName": "Oliver", "avatarUrl": null },
  "playbackUrl": "/videos/7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11/master.m3u8",
  "thumbnailUrl": "/videos/7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11/thumbnail.jpg",
  "status": "READY",
  "failureReason": null,
  "moderationStatus": "APPROVED",
  "uploadRetryUntil": null
}
```

* `playbackUrl` and `thumbnailUrl` are relative to the site and are null unless the video is `READY` and not `REJECTED`. D5 confirms the exact file names.
* `durationSeconds` is null until the video is `READY`.
* `uploadRetryUntil` has a value only while the video is `UPLOADING` (one hour after creation).
* **Visibility.** Everyone sees public videos. The owner and the admin also see the rest, except deleted ones.

## 4. Uploading

### `POST /videos`
```json
{ "title": "Mi primer video", "description": "", "durationSeconds": 612, "sizeBytes": 183500800 }
```
`title`: 1 to 100 characters. `description`: up to 2000. The browser reads `durationSeconds` and `sizeBytes` from the file. They allow an early rejection (422) **before a slot is used**; they are not trusted. The real checks are made by S3 and the worker.

Response 201:
```json
{
  "video": { "id": "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11", "status": "UPLOADING" },
  "upload": {
    "url": "https://<raw-bucket>.s3.us-east-1.amazonaws.com/",
    "fields": { "key": "raw/7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11.mp4", "policy": "..." },
    "expiresAt": "2026-12-23T18:15:00Z"
  }
}
```
`video` is the full object from section 3, shortened here. Errors, in order: the table in `limits-and-abuse.md` §2, with 400 `VALIDATION_FAILED` right after `EMAIL_NOT_VERIFIED`.

### Flow in the browser
1. Accept only MP4 files. Read duration and size, and warn before calling the API if they exceed the limits given by `GET /me`.
2. Call `POST /videos`.
3. Send `multipart/form-data` to `upload.url` with **every** field unchanged and the file **last**. The Firebase token is never sent to S3. S3 answers 2xx on success.
4. Go to "My videos" and poll `GET /me/videos` every 10 s while any video is `UPLOADING` or `PROCESSING`. There is no "upload finished" call: the backend learns it from the queue.

If the upload is interrupted, call `POST /videos/{id}/upload-permission`. It returns 200 with only the content of the `upload` object (`url`, `fields` and `expiresAt`), uses no slot, and works while the video is `UPLOADING` and before `uploadRetryUntil`; otherwise 409 `UPLOAD_WINDOW_CLOSED`. After a 409 `UPLOAD_IN_PROGRESS`, the unfinished video is in `GET /me/videos`.

Its errors, in order: 401 and 403 `EMAIL_NOT_VERIFIED`; 404 `NOT_FOUND`, or 403 `FORBIDDEN` for a caller who can see the video but does not own it (section 1); 503 `UPLOADS_DISABLED`; 403 `UPLOAD_NOT_ALLOWED`; 409 `UPLOAD_WINDOW_CLOSED`. The admin is exempt from `UPLOADS_DISABLED` and `UPLOAD_NOT_ALLOWED`, but can only renew their own uploads.

## 5. Other endpoints

**`GET /me`.** The user is created on the first authenticated request to any endpoint, with `displayName` from the token's `name` claim (`Usuario` if missing) and `avatarUrl` from its `picture` claim (`data-model.md` §5). `GET /me` also updates both from the current token.
```json
{
  "id": "0b9c1f0e-55c4-4a55-8a53-6c1f7f2f7b10",
  "displayName": "Oliver",
  "avatarUrl": null,
  "isAdmin": false,
  "uploads": {
    "allowed": true,
    "slotsUsed": 1,
    "slotsMax": 3,
    "maxDurationSeconds": 900,
    "maxFileBytes": 1073741824
  }
}
```
`allowed` combines `uploadsEnabled` and `canUpload`. For the admin, `allowed` is always true, `slotsMax` is null, `maxDurationSeconds` is 3600 and `maxFileBytes` is 5368709120. `isAdmin` only decides what the interface shows; the backend checks every admin request.

**`PATCH /videos/{id}`** accepts `title`, `description` or both, in any state, and returns the video. It does not change the moderation status. A `null` field counts as not sent, and a body without either field returns 400 `VALIDATION_FAILED`. Validation errors come before 404 and 403.

**`DELETE /videos/{id}`** returns 204. While `UPLOADING` or `PROCESSING` it returns 409 `VIDEO_NOT_FINISHED`. The slot is not returned.

**`POST /videos/{id}/views`** has no body and returns 204, also when the view is not counted (once per user and video every 30 min). The player calls it when playback starts. Only public videos count: for any other video, the owner and the admin get 204 without counting, and everyone else gets 404.

## 6. Admin

Every `/admin/*` endpoint returns 401 `UNAUTHENTICATED` without a valid token, and 403 `FORBIDDEN` when the caller's Firebase UID is not in the admin list (`limits-and-abuse.md` §2). An account that is not Google or has no verified email gets 403 `EMAIL_NOT_VERIFIED`, as in any endpoint that needs a user (section 1). All of these are decided before looking for the video or the user, so they do not reveal whether it exists.

**`GET /admin/videos?moderation=PENDING`** lists `READY` videos with that moderation status, oldest first. It accepts `PENDING` (default), `APPROVED` or `REJECTED`. Each video also carries `ownerCanUpload`, so the interface can show whether its owner is blocked. No other endpoint returns this field.

**`PUT /admin/videos/{id}/moderation`** with `{ "status": "APPROVED" }` or `{ "status": "REJECTED" }` returns the video. An approved video can be rejected later. Errors, in order: 400 `VALIDATION_FAILED`, 404 `NOT_FOUND`, 409 `VIDEO_NOT_READY`, and 409 `MODERATION_FINAL` when approving a rejected video.
* Repeating the same decision returns 200 and changes nothing.
* Rejecting is saved first and then deletes the converted files. If S3 fails, the video stays rejected, the response is still 200 and the failure is only in the log. Repeating `REJECTED` tries to delete the files again: this is the manual retry.

**`PUT /admin/users/{id}/can-upload`** with `{ "canUpload": false }` returns 204, or 404 `NOT_FOUND` if the user does not exist. The user id comes from `owner.id` of any of their videos. It takes effect on the next upload request of that user.

**`GET /admin/settings`** returns `{ "uploadsEnabled": true }`. **`PUT /admin/settings`** with `{ "uploadsEnabled": false }` returns the settings, in the same shape.

## 7. Phase 8: reactions and comments

Designed now, built in Phase 8. All of them apply only to public videos: for any other video they return 404 `NOT_FOUND` to everyone, its owner and the admin included.

| Method and path | Access | Purpose |
|---|---|---|
| `PUT /videos/{id}/reaction` | User | Body `{ "value": "LIKE" }` or `"DISLIKE"`; replaces the previous one; 204 |
| `DELETE /videos/{id}/reaction` | User | Remove the reaction; 204 even if there was none |
| `GET /videos/{id}/comments` | Public | Newest first, paginated |
| `POST /videos/{id}/comments` | User | Body `{ "body": "..." }`, 1 to 1000 characters; 201 with the comment |
| `DELETE /comments/{id}` | Comment author, Admin | 204 |

The video object gains `likeCount`, `dislikeCount` and `myReaction` (`"LIKE"`, `"DISLIKE"` or null).

```json
{
  "id": "c1b7c0de-0d5e-4a43-9a53-0a4a3f3b9f77",
  "body": "Buen video",
  "createdAt": "2026-12-23T18:30:00Z",
  "author": { "id": "0b9c1f0e-55c4-4a55-8a53-6c1f7f2f7b10", "displayName": "Oliver", "avatarUrl": null }
}
```

Comments are plain text; the frontend never renders them as HTML. 429 `COMMENT_RATE_LIMITED` includes `Retry-After` in seconds.
