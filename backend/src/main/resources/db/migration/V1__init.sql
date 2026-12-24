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
