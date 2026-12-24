package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.config.UploadProperties;
import com.oliveresm.youtubeclone.usage.ProcessingUsage;
import com.oliveresm.youtubeclone.user.UploadSlots;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a video together with its reservation (docs/limits-and-abuse.md section 3), in one transaction: any
 * exception leaves nothing reserved. Lock order: user, day counter, month counter.
 */
@Component
class UploadReservation {

    private final JdbcClient jdbc;
    private final UploadSlots uploadSlots;
    private final ProcessingUsage processingUsage;
    private final UploadProperties properties;

    UploadReservation(
            JdbcClient jdbc, UploadSlots uploadSlots, ProcessingUsage processingUsage, UploadProperties properties) {
        this.jdbc = jdbc;
        this.uploadSlots = uploadSlots;
        this.processingUsage = processingUsage;
        this.properties = properties;
    }

    /** Takes no lock and waits for nobody. Same condition as the index {@code videos_one_upload_per_owner}. */
    boolean hasUploadInProgress(UUID userId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM videos
                         WHERE owner_id = :user AND status = 'UPLOADING' AND reserved_seconds > 0)
                        """)
                .param("user", userId)
                .query(Boolean.class)
                .single();
    }

    @Transactional
    void reserve(NewVideo video) {
        if (!uploadSlots.lock(video.ownerId())) {
            throw new ApiException(ApiError.UPLOAD_NOT_ALLOWED);
        }
        // Again, now that no other upload of this user can start. Without this, the insert could wait for an open
        // settlement of that upload, which in turn waits for the user: a deadlock
        if (hasUploadInProgress(video.ownerId())) {
            throw new ApiException(ApiError.UPLOAD_IN_PROGRESS);
        }
        if (!uploadSlots.take(video.ownerId(), properties.slotsPerAccount())) {
            throw new ApiException(ApiError.UPLOAD_SLOTS_EXHAUSTED);
        }
        long seconds = properties.user().maxDuration().toSeconds();
        if (!processingUsage.reserve(
                day(video.createdAt()),
                seconds,
                properties.dailyLimit().toSeconds(),
                properties.monthlyLimit().toSeconds())) {
            throw new ApiException(ApiError.DEMO_LIMIT_REACHED);
        }
        insert(video, seconds, ModerationStatus.PENDING);
    }

    /** The admin takes no slot and no time, and needs no approval. */
    @Transactional
    void createForAdmin(NewVideo video) {
        insert(video, 0, ModerationStatus.APPROVED);
    }

    private void insert(NewVideo video, long reservedSeconds, ModerationStatus moderation) {
        jdbc.sql("""
                        INSERT INTO videos (id, owner_id, title, description, moderation_status,
                                            reserved_seconds, reserved_on, created_at)
                        VALUES (:id, :owner, :title, :description, :moderation, :reserved, :day, :createdAt)
                        """)
                .param("id", video.id())
                .param("owner", video.ownerId())
                .param("title", video.title())
                .param("description", video.description())
                .param("moderation", moderation.name())
                .param("reserved", reservedSeconds)
                .param("day", day(video.createdAt()))
                .param("createdAt", video.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    private static LocalDate day(Instant instant) {
        return LocalDate.ofInstant(instant, ZoneOffset.UTC);
    }

    record NewVideo(UUID id, UUID ownerId, String title, String description, Instant createdAt) {}
}
