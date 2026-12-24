package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.user.CurrentUser;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** View counter and view events (docs/data-model.md section 5). */
@Component
class VideoViews {

    /** A user adds at most one view per video in this time. */
    private static final Duration REPEAT_AFTER = Duration.ofMinutes(30);

    private final JdbcClient jdbc;
    private final VideoQueries videos;
    private final Clock clock;

    VideoViews(JdbcClient jdbc, VideoQueries videos, Clock clock) {
        this.jdbc = jdbc;
        this.videos = videos;
        this.clock = clock;
    }

    /**
     * Lock order: video, user (through the foreign key of the event).
     *
     * @param caller null for a visitor
     */
    @Transactional
    public void register(UUID id, CurrentUser caller) {
        // Locks the video, so simultaneous views of one user run one at a time
        boolean isPublic = jdbc.sql("SELECT 1 FROM videos WHERE id = :id AND " + VideoQueries.IS_PUBLIC
                        + " FOR NO KEY UPDATE")
                .param("id", id)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!isPublic) {
            // Not counted. Still a 404 for whoever cannot see the video
            videos.visible(id, caller);
            return;
        }
        if (caller == null || addEvent(id, caller.id())) {
            jdbc.sql("UPDATE videos SET view_count = view_count + 1 WHERE id = :id").param("id", id).update();
        }
    }

    /** @return false if this user has a recent view of this video */
    private boolean addEvent(UUID videoId, UUID userId) {
        OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
        return jdbc.sql("""
                        INSERT INTO events (user_id, video_id, event_type, occurred_at)
                        SELECT :user, :video, 'VIEW', :now
                         WHERE NOT EXISTS (SELECT 1 FROM events
                                WHERE user_id = :user AND video_id = :video AND event_type = 'VIEW'
                                  AND occurred_at > :since)
                        """)
                .param("user", userId)
                .param("video", videoId)
                .param("now", now)
                .param("since", now.minus(REPEAT_AFTER))
                .update() == 1;
    }
}
