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
import java.util.function.Function;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads videos with their owner, in one query, and decides who can see them (docs/api-contract.md section 3). */
@Component
public class VideoQueries {

    /** Condition of a public video (docs/data-model.md section 4). */
    static final String IS_PUBLIC = "status = 'READY' AND moderation_status = 'APPROVED' AND deleted_at IS NULL";

    private static final String SELECT = """
            SELECT v.id, v.title, v.description, v.duration_seconds, v.view_count, v.created_at, v.status,
                   v.failure_reason, v.moderation_status, v.owner_id, u.display_name, u.avatar_url, u.can_upload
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
    public VideoResponse visible(UUID id, CurrentUser caller) {
        return jdbc.sql(SELECT + "v.id = :id AND deleted_at IS NULL")
                .param("id", id)
                .query(this::map)
                .optional()
                .filter(video -> isPublic(video)
                        || (caller != null && (caller.admin() || caller.id().equals(video.owner().id()))))
                .orElseThrow(() -> new ApiException(ApiError.NOT_FOUND));
    }

    /** @param cursor null for the first page */
    VideoPage<VideoResponse> publicVideos(int limit, String cursor) {
        return page(IS_PUBLIC, new HashMap<>(), Order.NEWEST_FIRST, limit, cursor, this::map, Function.identity());
    }

    /** @param cursor null for the first page */
    VideoPage<VideoResponse> ownedBy(UUID owner, int limit, String cursor) {
        return page(
                "owner_id = :owner AND deleted_at IS NULL",
                new HashMap<>(Map.of("owner", owner)),
                Order.NEWEST_FIRST,
                limit,
                cursor,
                this::map,
                Function.identity());
    }

    /**
     * READY videos with this moderation status, oldest first. Only for the admin.
     *
     * @param cursor null for the first page
     */
    public VideoPage<ModerationVideo> moderationQueue(ModerationStatus moderation, int limit, String cursor) {
        return page(
                "status = 'READY' AND moderation_status = :moderation AND deleted_at IS NULL",
                new HashMap<>(Map.of("moderation", moderation.name())),
                Order.OLDEST_FIRST,
                limit,
                cursor,
                (row, number) -> new ModerationVideo(map(row, number), row.getBoolean("can_upload")),
                ModerationVideo::video);
    }

    private <T> VideoPage<T> page(
            String condition,
            Map<String, Object> params,
            Order order,
            int limit,
            String cursor,
            RowMapper<T> mapper,
            Function<T, VideoResponse> video) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validationFailed(Map.of("limit", "must be between 1 and " + MAX_LIMIT));
        }
        String sql = SELECT + condition;
        if (cursor != null) {
            PageCursor last = PageCursor.decode(cursor);
            sql += " AND (v.created_at, v.id) " + order.after + " (:createdAt, :id)";
            params.put("createdAt", last.createdAt().atOffset(ZoneOffset.UTC));
            params.put("id", last.id());
        }
        // One more than requested tells whether there is another page
        params.put("limit", limit + 1);
        List<T> videos = jdbc.sql(sql + " ORDER BY v.created_at " + order.direction + ", v.id " + order.direction
                        + " LIMIT :limit")
                .params(params)
                .query(mapper)
                .list();
        if (videos.size() <= limit) {
            return new VideoPage<>(videos, null);
        }
        PageCursor last = PageCursor.after(video.apply(videos.get(limit - 1)));
        return new VideoPage<>(videos.subList(0, limit), last.encode());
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

    private enum Order {
        NEWEST_FIRST("DESC", "<"),
        OLDEST_FIRST("ASC", ">");

        final String direction;
        /** Compares a video with the cursor to know if it comes later. */
        final String after;

        Order(String direction, String after) {
            this.direction = direction;
            this.after = after;
        }
    }
}
