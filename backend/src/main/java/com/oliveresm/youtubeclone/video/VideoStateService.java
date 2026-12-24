package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.usage.ProcessingUsage;
import com.oliveresm.youtubeclone.user.UploadSlots;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * State changes of a video (docs/data-model.md section 4) and the settlement of its reservation
 * (docs/limits-and-abuse.md section 4), in one transaction.
 *
 * <p>Every method returns false, without failing, when the change does not apply: a repeated or out-of-order
 * message, or an unknown video. Lock order: video, user, day counter, month counter.
 */
@Service
public class VideoStateService {

    private static final int NOTHING = 0;
    /** The settlement never charges more than what was reserved. */
    private static final int ALL_RESERVED = Integer.MAX_VALUE;

    private final JdbcClient jdbc;
    private final UploadSlots uploadSlots;
    private final ProcessingUsage processingUsage;

    VideoStateService(JdbcClient jdbc, UploadSlots uploadSlots, ProcessingUsage processingUsage) {
        this.jdbc = jdbc;
        this.uploadSlots = uploadSlots;
        this.processingUsage = processingUsage;
    }

    /** The uploaded file was accepted. */
    @Transactional
    public boolean processingStarted(UUID videoId) {
        return jdbc.sql("""
                        UPDATE videos SET status = 'PROCESSING', processing_started_at = now()
                         WHERE id = :id AND status = 'UPLOADING'
                        """)
                .param("id", videoId)
                .update() == 1;
    }

    @Transactional
    public boolean transcodeComplete(UUID videoId, int durationSeconds) {
        boolean changed = jdbc.sql("""
                        UPDATE videos
                           SET status = 'READY', failure_reason = NULL, duration_seconds = :duration, ready_at = now()
                         WHERE id = :id AND status IN ('UPLOADING', 'PROCESSING', 'FAILED')
                        """)
                .param("id", videoId)
                .param("duration", durationSeconds)
                .update() == 1;
        if (changed) {
            settle(videoId, durationSeconds, false);
        }
        return changed;
    }

    /** @param reason one of the reasons that the worker reports */
    @Transactional
    public boolean transcodeError(UUID videoId, FailureReason reason) {
        int charge = switch (reason) {
            case TOO_LONG, INVALID_VIDEO -> NOTHING;
            case TRANSCODE_FAILED -> ALL_RESERVED;
            case UPLOAD_EXPIRED, STUCK ->
                throw new IllegalArgumentException(reason + " is not a transcode error");
        };
        return fail(videoId, reason, charge, false, VideoStatus.UPLOADING, VideoStatus.PROCESSING);
    }

    /** The upload did not finish before its deadline. The only outcome that releases the slot. */
    @Transactional
    public boolean uploadExpired(UUID videoId) {
        return fail(videoId, FailureReason.UPLOAD_EXPIRED, NOTHING, true, VideoStatus.UPLOADING);
    }

    /** The conversion never reported a result. */
    @Transactional
    public boolean stuck(UUID videoId) {
        return fail(videoId, FailureReason.STUCK, ALL_RESERVED, false, VideoStatus.PROCESSING);
    }

    private boolean fail(UUID videoId, FailureReason reason, int charge, boolean releaseSlot, VideoStatus... from) {
        boolean changed = jdbc.sql("""
                        UPDATE videos SET status = 'FAILED', failure_reason = :reason
                         WHERE id = :id AND status IN (:from)
                        """)
                .param("id", videoId)
                .param("reason", reason.name())
                .param("from", List.of(from).stream().map(Enum::name).toList())
                .update() == 1;
        if (changed) {
            settle(videoId, charge, releaseSlot);
        }
        return changed;
    }

    /** Runs after the state change, which already locked the video. Does nothing if it was settled before. */
    private void settle(UUID videoId, int charge, boolean releaseSlot) {
        jdbc.sql("""
                        UPDATE videos SET charged_seconds = LEAST(:charge, reserved_seconds)
                         WHERE id = :id AND charged_seconds IS NULL
                        RETURNING owner_id, reserved_on, reserved_seconds, charged_seconds
                        """)
                .param("id", videoId)
                .param("charge", charge)
                .query(Settlement.class)
                .optional()
                .ifPresent(settlement -> {
                    // Admin videos reserve 0 s and never took a slot
                    if (releaseSlot && settlement.reservedSeconds() > 0) {
                        uploadSlots.release(settlement.ownerId());
                    }
                    processingUsage.giveBack(
                            settlement.reservedOn(), settlement.reservedSeconds() - settlement.chargedSeconds());
                });
    }

    record Settlement(UUID ownerId, LocalDate reservedOn, int reservedSeconds, int chargedSeconds) {}
}
