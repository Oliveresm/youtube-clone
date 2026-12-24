package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.UploadProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Marks as FAILED the videos that will not finish (docs/limits-and-abuse.md section 4). Each video has its own
 * transaction, which checks its state again, so two instances can run at once.
 */
@Component
@EnableConfigurationProperties(CleanupProperties.class)
class CleanupJob {

    private static final Logger log = LoggerFactory.getLogger(CleanupJob.class);

    private final JdbcClient jdbc;
    private final VideoStateService states;
    private final UploadProperties uploads;
    private final CleanupProperties cleanup;
    private final Clock clock;

    CleanupJob(
            JdbcClient jdbc,
            VideoStateService states,
            UploadProperties uploads,
            CleanupProperties cleanup,
            Clock clock) {
        this.jdbc = jdbc;
        this.states = states;
        this.uploads = uploads;
        this.cleanup = cleanup;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${app.cleanup.initial-delay}", fixedDelayString = "${app.cleanup.interval}")
    void run() {
        Instant now = clock.instant();
        List<UUID> expired = find(
                "SELECT id FROM videos WHERE status = 'UPLOADING' AND created_at < :limit",
                now.minus(uploads.deadline()).minus(cleanup.uploadMargin()));
        failEach(expired, FailureReason.UPLOAD_EXPIRED, states::uploadExpired);
        List<UUID> stuck = find(
                "SELECT id FROM videos WHERE status = 'PROCESSING' AND processing_started_at < :limit",
                now.minus(cleanup.stuckAfter()));
        failEach(stuck, FailureReason.STUCK, states::stuck);
    }

    private List<UUID> find(String sql, Instant limit) {
        return jdbc.sql(sql).param("limit", limit.atOffset(ZoneOffset.UTC)).query(UUID.class).list();
    }

    private static void failEach(List<UUID> ids, FailureReason reason, Predicate<UUID> change) {
        for (UUID id : ids) {
            try {
                if (change.test(id)) {
                    log.info("Video {} marked as FAILED: {}", id, reason);
                }
            } catch (RuntimeException e) {
                // The next run tries again
                log.error("Could not mark video {} as {}", id, reason, e);
            }
        }
    }
}
