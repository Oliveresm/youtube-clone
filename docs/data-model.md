# Data Model (D2)

PostgreSQL schema. The rules behind limits, settlement and moderation are in `limits-and-abuse.md`; this file only defines how they are stored.

## 1. Overview

| Table | Purpose | Built in |
|---|---|---|
| `users` | One row per Firebase account, with its used slots | Phase 3 |
| `videos` | Metadata, state, moderation and time reservation | Phase 3 |
| `processing_usage` | Daily and monthly counters of the global brake | Phase 3 |
| `app_settings` | Single row with runtime switches | Phase 3 |
| `events` | Append-only history for the future recommender | Phase 3 |
| `reactions` | Current like or dislike per user and video | Phase 8 |
| `comments` | Comments | Phase 8 |

Conventions: UUID keys for anything that appears in a URL, `timestamptz` in UTC, states as text with a `CHECK` (easier to change in a migration than a PostgreSQL enum).

## 2. Migrations

Flyway, in `backend/src/main/resources/db/migration`. It runs when the application starts. Hibernate uses `ddl-auto=validate` and never changes the schema. An applied migration is never edited; changes go in a new one.

## 3. Phase 3 schema

`V1__init.sql`

```sql
CREATE TABLE users (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    firebase_uid      varchar(128) NOT NULL UNIQUE,
    display_name      varchar(100) NOT NULL,
    avatar_url        text,
    can_upload        boolean      NOT NULL DEFAULT true,
    upload_slots_used integer      NOT NULL DEFAULT 0 CHECK (upload_slots_used >= 0),
    created_at        timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE videos (
    id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id              uuid          NOT NULL REFERENCES users (id),
    title                 varchar(100)  NOT NULL CHECK (length(trim(title)) > 0),
    description           varchar(2000) NOT NULL DEFAULT '',
    status                varchar(20)   NOT NULL DEFAULT 'UPLOADING'
        CHECK (status IN ('UPLOADING', 'PROCESSING', 'READY', 'FAILED')),
    failure_reason        varchar(30)
        CHECK (failure_reason IN ('UPLOAD_EXPIRED', 'TOO_LONG', 'INVALID_VIDEO',
                                  'TRANSCODE_FAILED', 'STUCK')),
    moderation_status     varchar(20)   NOT NULL DEFAULT 'PENDING'
        CHECK (moderation_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    duration_seconds      integer       CHECK (duration_seconds > 0),
    view_count            bigint        NOT NULL DEFAULT 0,
    reserved_seconds      integer       NOT NULL CHECK (reserved_seconds >= 0),
    reserved_on           date          NOT NULL,
    charged_seconds       integer,
    created_at            timestamptz   NOT NULL DEFAULT now(),
    processing_started_at timestamptz,
    ready_at              timestamptz,
    deleted_at            timestamptz,
    CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL)),
    CHECK (status <> 'READY' OR duration_seconds IS NOT NULL),
    CHECK (charged_seconds BETWEEN 0 AND reserved_seconds)
);

-- One upload in progress per account. Admin uploads reserve 0 s and are exempt.
CREATE UNIQUE INDEX videos_one_upload_per_owner
    ON videos (owner_id) WHERE status = 'UPLOADING' AND reserved_seconds > 0;

-- Public list
CREATE INDEX videos_public
    ON videos (created_at DESC, id DESC)
    WHERE status = 'READY' AND moderation_status = 'APPROVED' AND deleted_at IS NULL;

-- "My videos"
CREATE INDEX videos_by_owner
    ON videos (owner_id, created_at DESC) WHERE deleted_at IS NULL;

-- Cleanup job
CREATE INDEX videos_unfinished
    ON videos (created_at) WHERE status IN ('UPLOADING', 'PROCESSING');

CREATE TABLE processing_usage (
    period_type  varchar(5) NOT NULL CHECK (period_type IN ('DAY', 'MONTH')),
    period_start date       NOT NULL,
    used_seconds integer    NOT NULL DEFAULT 0 CHECK (used_seconds >= 0),
    PRIMARY KEY (period_type, period_start)
);

CREATE TABLE app_settings (
    id              smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    uploads_enabled boolean NOT NULL DEFAULT true
);
INSERT INTO app_settings DEFAULT VALUES;

CREATE TABLE events (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     uuid        NOT NULL REFERENCES users (id),
    video_id    uuid        NOT NULL REFERENCES videos (id),
    event_type  varchar(20) NOT NULL
        CHECK (event_type IN ('VIEW', 'LIKE', 'DISLIKE', 'REACTION_REMOVED', 'COMMENT')),
    occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX events_user_video ON events (user_id, video_id, occurred_at DESC);
```

## 4. Video states

| From | To | Trigger |
|---|---|---|
| `UPLOADING` | `PROCESSING` | Message `PROCESSING_STARTED`: the file was accepted and is waiting or converting |
| `UPLOADING`, `PROCESSING` | `FAILED` | Message `TRANSCODE_ERROR` |
| `UPLOADING` | `FAILED` (`UPLOAD_EXPIRED`) | Cleanup job. Never from `PROCESSING`: the upload was accepted in the meantime, so its slot must not be released |
| `PROCESSING` | `FAILED` (`STUCK`) | Cleanup job |
| `UPLOADING`, `PROCESSING`, `FAILED` | `READY` | Message `TRANSCODE_COMPLETE` (clears `failure_reason`) |

`READY` is final. Every change is an `UPDATE` that names the allowed previous states in its `WHERE`, so repeated or out-of-order messages change 0 rows and are ignored.

`moderation_status` is independent of `status`. A video is **public** when it is `READY`, `APPROVED` and not deleted. Admin videos are created as `APPROVED`.

## 5. Notes per table

* **`users`.** Created on the first authenticated request to any endpoint, with `display_name` from the token's `name` claim, cut to its first 100 characters (`Usuario` if the claim is missing) and `avatar_url` from its `picture` claim (null if missing). `GET /me` updates both from the current token. The email is not stored because nothing needs it. Whether an account is admin is not stored either; it comes from configuration.
* **`videos`, deletion.** The owner or the admin can delete. Deleting sets `deleted_at` and removes the converted files from S3; the original in the raw bucket expires on its own after 7 days. The row stays, because the events refer to it. A video can be deleted only in `READY` or `FAILED`; otherwise a conversion could still be running (409).
* **`videos`, file locations.** S3 keys derive from the video id, so no URL is stored. D5 defines the exact keys.
* **`videos`, reservation.** `charged_seconds` is null until the reservation is settled (`limits-and-abuse.md` §4). A failed or stuck conversion is charged `reserved_seconds`, not a fixed 15 min, so an admin video (which reserves 0) is charged 0.
* **`events`, views.** A signed-in view adds an event and increments `view_count`, at most once per user and video every 30 min. An anonymous view only increments the counter: it is useless for the recommender, and storing it would let anyone fill the disk.

## 6. Phase 8 schema

Designed now, created in Phase 8. The migration number will be the next one available.

```sql
CREATE TABLE reactions (
    user_id    uuid        NOT NULL REFERENCES users (id),
    video_id   uuid        NOT NULL REFERENCES videos (id),
    value      smallint    NOT NULL CHECK (value IN (-1, 1)),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, video_id)
);
CREATE INDEX reactions_by_video ON reactions (video_id, value);

CREATE TABLE comments (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    video_id   uuid          NOT NULL REFERENCES videos (id),
    user_id    uuid          NOT NULL REFERENCES users (id),
    body       varchar(1000) NOT NULL CHECK (length(trim(body)) > 0),
    created_at timestamptz   NOT NULL DEFAULT now(),
    deleted_at timestamptz
);
CREATE INDEX comments_by_video ON comments (video_id, created_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX comments_by_user  ON comments (user_id, created_at DESC);
```

Like and dislike totals are counted from `reactions`; at this scale a stored counter is not worth keeping in sync. Each change also adds a row to `events`, because `reactions` only keeps the current value.

## 7. Export for the recommender

The export reads `events` plus the title, description and duration of each video. It replaces `user_id` with a keyed hash and leaves out names, avatars, Firebase UIDs and comment text. The mechanism is not defined and belongs to no current phase (`implementation-plan.md`, "Later").
