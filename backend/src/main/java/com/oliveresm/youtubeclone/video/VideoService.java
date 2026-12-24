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
public class VideoService {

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
        deleteFiles(id);
    }

    /**
     * For a video that is already deleted or rejected in the database, with the change committed. If S3 fails, the
     * video stays as it is and the files are left behind: repeating the rejection tries again, and the files of a
     * deleted video have to be deleted by hand.
     */
    public void deleteFiles(UUID id) {
        try {
            files.deleteAll(id);
        } catch (RuntimeException e) {
            log.error("Could not delete the files of deleted or rejected video {}", id, e);
        }
    }

    /**
     * Deletes the files of a video that is deleted or rejected; any other video keeps them. For a conversion that
     * finished after that (docs/worker-contract.md section 6). Must run outside a transaction.
     *
     * @throws RuntimeException if some file may still exist, so that the caller can try again
     */
    public void deleteFilesIfHidden(UUID id) {
        boolean hidden = jdbc.sql("""
                        SELECT deleted_at IS NOT NULL OR moderation_status = 'REJECTED' FROM videos WHERE id = :id
                        """)
                .param("id", id)
                .query(Boolean.class)
                .optional()
                .orElse(false);
        if (hidden) {
            files.deleteAll(id);
        }
    }

    private static boolean isOwner(CurrentUser user, VideoResponse video) {
        return video.owner().id().equals(user.id());
    }
}
