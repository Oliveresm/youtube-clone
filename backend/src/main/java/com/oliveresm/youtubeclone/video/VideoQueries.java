package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.config.UploadProperties;
import com.oliveresm.youtubeclone.user.CurrentUser;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads videos with their owner, in one query, and decides who can see them (docs/api-contract.md section 3). */
@Component
class VideoQueries {

    /** Condition of a public video (docs/data-model.md section 4). */
    static final String IS_PUBLIC = "status = 'READY' AND moderation_status = 'APPROVED' AND deleted_at IS NULL";

    private static final String SELECT = """
            SELECT v.id, v.title, v.description, v.duration_seconds, v.view_count, v.created_at, v.status,
                   v.failure_reason, v.moderation_status, v.owner_id, u.display_name, u.avatar_url
              FROM videos v JOIN users u ON u.id = v.owner_id
             WHERE\s""";
    private static final int MAX_LIMIT = 50;

    private final JdbcClient jdbc;
    private final UploadProperties uploads;

    VideoQueries(JdbcClient jdbc, UploadProperties uploads) {
        this.jdbc = jdbc;
        this.uploads = uploads;
    }

    /**
     * A video that the caller can see. Otherwise 404, which does not reveal whether it exists.
     *
     * @param caller null for a visitor
     */
    VideoResponse visible(UUID id, CurrentUser caller) {
        return jdbc.sql(SELECT + "v.id = :id AND deleted_at IS NULL")
                .param("id", id)
                .query(this::map)
                .optional()
                .filter(video -> isPublic(video)
                        || (caller != null && (caller.admin() || caller.id().equals(video.owner().id()))))
                .orElseThrow(() -> new ApiException(ApiError.NOT_FOUND));
    }

    /** @param cursor null for the first page */
    VideoPage publicVideos(int limit, String cursor) {
        return page(IS_PUBLIC, new HashMap<>(), limit, cursor);
    }

    /** @param cursor null for the first page */
    VideoPage ownedBy(UUID owner, int limit, String cursor) {
        return page("owner_id = :owner AND deleted_at IS NULL", new HashMap<>(Map.of("owner", owner)), limit, cursor);
    }

    private VideoPage page(String condition, Map<String, Object> params, int limit, String cursor) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validationFailed(Map.of("limit", "must be between 1 and " + MAX_LIMIT));
        }
        String sql = SELECT + condition;
        if (cursor != null) {
            PageCursor last = PageCursor.decode(cursor);
            sql += " AND (v.created_at, v.id) < (:createdAt, :id)";
            params.put("createdAt", last.createdAt().atOffset(ZoneOffset.UTC));
            params.put("id", last.id());
        }
        // One more than requested tells whether there is another page
        params.put("limit", limit + 1);
        List<VideoResponse> videos = jdbc.sql(sql + " ORDER BY v.created_at DESC, v.id DESC LIMIT :limit")
                .params(params)
                .query(this::map)
                .list();
        if (videos.size() <= limit) {
            return new VideoPage(videos, null);
        }
        return new VideoPage(videos.subList(0, limit), PageCursor.after(videos.get(limit - 1)).encode());
    }

    private static boolean isPublic(VideoResponse video) {
        return video.status() == VideoStatus.READY && video.moderationStatus() == ModerationStatus.APPROVED;
    }

    private VideoResponse map(ResultSet row, int number) throws SQLException {
        UUID id = row.getObject("id", UUID.class);
        Instant createdAt = row.getObject("created_at", OffsetDateTime.class).toInstant();
        VideoStatus status = VideoStatus.valueOf(row.getString("status"));
        ModerationStatus moderation = ModerationStatus.valueOf(row.getString("moderation_status"));
        String failure = row.getString("failure_reason");
        // The files of a rejected video no longer exist. Names: docs/worker-contract.md section 5
        boolean playable = status == VideoStatus.READY && moderation != ModerationStatus.REJECTED;
        return new VideoResponse(
                id,
                row.getString("title"),
                row.getString("description"),
                row.getObject("duration_seconds", Integer.class),
                row.getLong("view_count"),
                createdAt,
                new VideoResponse.Owner(
                        row.getObject("owner_id", UUID.class),
                        row.getString("display_name"),
                        row.getString("avatar_url")),
                playable ? "/videos/" + id + "/master.m3u8" : null,
                playable ? "/videos/" + id + "/thumbnail.jpg" : null,
                status,
                failure == null ? null : FailureReason.valueOf(failure),
                moderation,
                status == VideoStatus.UPLOADING ? createdAt.plus(uploads.retryWindow()) : null);
    }
}
