package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.user.CurrentUser;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Edits and deletes videos (docs/api-contract.md section 5). */
@Service
class VideoService {

    private static final Logger log = LoggerFactory.getLogger(VideoService.class);

    private final JdbcClient jdbc;
    private final VideoQueries videos;
    private final VideoFiles files;

    VideoService(JdbcClient jdbc, VideoQueries videos, VideoFiles files) {
        this.jdbc = jdbc;
        this.videos = videos;
        this.files = files;
    }

    VideoResponse update(CurrentUser user, UUID id, UpdateVideoRequest request) {
        request.validate();
        if (!isOwner(user, videos.visible(id, user))) {
            throw new ApiException(ApiError.FORBIDDEN);
        }
        jdbc.sql("""
                        UPDATE videos
                           SET title = coalesce(:title, title), description = coalesce(:description, description)
                         WHERE id = :id AND deleted_at IS NULL
                        """)
                .param("title", request.title())
                .param("description", request.description())
                .param("id", id)
                .update();
        // 404 if it was deleted in the meantime
        return videos.visible(id, user);
    }

    /**
     * Must run outside a transaction: the update commits on its own, so the files are deleted only once the video
     * is gone for everyone, and no lock is held while waiting for S3.
     */
    void delete(CurrentUser user, UUID id) {
        if (!user.admin() && !isOwner(user, videos.visible(id, user))) {
            throw new ApiException(ApiError.FORBIDDEN);
        }
        // While it is not finished, a conversion could still be running
        boolean deleted = jdbc.sql("""
                        UPDATE videos SET deleted_at = now()
                         WHERE id = :id AND deleted_at IS NULL AND status IN ('READY', 'FAILED')
                        """)
                .param("id", id)
                .update() == 1;
        if (!deleted) {
            // 404 if it does not exist or another request has just deleted it
            videos.visible(id, user);
            throw new ApiException(ApiError.VIDEO_NOT_FINISHED);
        }
        try {
            files.deleteAll(id);
        } catch (RuntimeException e) {
            // The video stays deleted. The files are left behind and have to be deleted by hand
            log.error("Could not delete the files of deleted video {}", id, e);
        }
    }

    private static boolean isOwner(CurrentUser user, VideoResponse video) {
        return video.owner().id().equals(user.id());
    }
}
