package com.oliveresm.youtubeclone.moderation;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.user.CurrentUser;
import com.oliveresm.youtubeclone.video.ModerationStatus;
import com.oliveresm.youtubeclone.video.VideoQueries;
import com.oliveresm.youtubeclone.video.VideoResponse;
import com.oliveresm.youtubeclone.video.VideoService;
import com.oliveresm.youtubeclone.video.VideoStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Approves and rejects videos (docs/limits-and-abuse.md section 6). */
@Service
class VideoModeration {

    private final JdbcClient jdbc;
    private final VideoQueries videos;
    private final VideoService service;

    VideoModeration(JdbcClient jdbc, VideoQueries videos, VideoService service) {
        this.jdbc = jdbc;
        this.videos = videos;
        this.service = service;
    }

    /**
     * Must run outside a transaction: the update commits on its own, so the files are deleted only once the rejection
     * is final, and no lock is held while waiting for S3. No update leaves REJECTED, so a simultaneous approval can
     * never publish a video without files.
     *
     * @param decision APPROVED or REJECTED
     */
    VideoResponse decide(CurrentUser admin, UUID id, ModerationStatus decision) {
        List<ModerationStatus> from = decision == ModerationStatus.REJECTED
                ? List.of(ModerationStatus.PENDING, ModerationStatus.APPROVED)
                : List.of(ModerationStatus.PENDING);
        boolean changed = jdbc.sql("""
                        UPDATE videos SET moderation_status = :decision
                         WHERE id = :id AND deleted_at IS NULL AND status = 'READY' AND moderation_status IN (:from)
                        """)
                .param("decision", decision.name())
                .param("id", id)
                .param("from", from.stream().map(Enum::name).toList())
                .update() == 1;
        if (!changed) {
            requireAlready(decision, videos.visible(id, admin));
        }
        if (decision == ModerationStatus.REJECTED) {
            // Also when it was already rejected: this is how the admin tries again after a failure of S3
            service.deleteFiles(id);
        }
        return videos.visible(id, admin);
    }

    private static void requireAlready(ModerationStatus decision, VideoResponse video) {
        if (video.status() == VideoStatus.READY) {
            if (video.moderationStatus() == decision) {
                return;
            }
            if (video.moderationStatus() == ModerationStatus.REJECTED) {
                throw new ApiException(ApiError.MODERATION_FINAL);
            }
        }
        // Also if it became ready just after the update
        throw new ApiException(ApiError.VIDEO_NOT_READY);
    }
}
