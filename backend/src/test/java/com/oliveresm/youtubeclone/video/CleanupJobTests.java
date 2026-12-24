package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Runs the job by hand: it is not scheduled here. */
class CleanupJobTests extends VideoTestBase {

    private static final Duration UPLOAD_LIMIT = Duration.ofHours(2).plusMinutes(10);
    private static final Duration PROCESSING_LIMIT = Duration.ofHours(24);

    @Autowired
    private CleanupJob job;

    @Test
    void anUploadExpiresAfterItsDeadlineAndMargin() {
        UUID id = insertReservedVideo(insertUser(OWNER, 1));

        clock.now = NOW.plus(UPLOAD_LIMIT);
        job.run();
        assertThat(state(id)).isEqualTo("UPLOADING");
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertUsage(RESERVED);

        clock.now = NOW.plus(UPLOAD_LIMIT).plusMillis(1);
        job.run();
        assertThat(state(id)).isEqualTo("FAILED UPLOAD_EXPIRED 0");
        assertThat(slotsUsed(OWNER)).isZero();
        assertUsage(0);

        // Nothing left to do
        job.run();
        assertThat(slotsUsed(OWNER)).isZero();
        assertUsage(0);
    }

    @Test
    void aConversionIsStuckAfter24HoursFromItsStart() {
        UUID id = insertReservedVideo(insertUser(OWNER, 1));
        // Accepted an hour after it was created
        Instant started = NOW.plus(Duration.ofHours(1));
        startProcessing(id, started);

        clock.now = started.plus(PROCESSING_LIMIT);
        job.run();
        assertThat(state(id)).isEqualTo("PROCESSING");

        clock.now = started.plus(PROCESSING_LIMIT).plusMillis(1);
        job.run();
        assertThat(state(id)).isEqualTo("FAILED STUCK 900");
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertUsage(RESERVED);
    }

    @Test
    void finishedVideosDoNotChange() {
        UUID owner = insertUser(OWNER, 1);
        UUID ready = insertVideo(owner, VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        UUID failed = insertVideo(owner, VideoStatus.FAILED, ModerationStatus.PENDING, false, NOW);
        String before = row(ready) + row(failed);

        clock.now = NOW.plus(Duration.ofDays(30));
        job.run();

        assertThat(row(ready) + row(failed)).isEqualTo(before);
    }

    @Test
    void aVideoThatFailsDoesNotStopTheOthers() {
        UUID firstUpload = insertReservedVideo(insertUser("a", 1));
        UUID brokenUpload = insertReservedVideo(insertUser("b", 1));
        UUID lastUpload = insertReservedVideo(insertUser("c", 1));
        UUID conversion = insertReservedVideo(insertUser("d", 1));
        startProcessing(conversion, NOW);
        // Without the counters of its day, its settlement fails
        jdbc.sql("UPDATE videos SET reserved_on = '2025-01-01' WHERE id = :id").param("id", brokenUpload).update();

        clock.now = NOW.plus(Duration.ofDays(2));
        job.run();

        assertThat(state(firstUpload)).isEqualTo("FAILED UPLOAD_EXPIRED 0");
        assertThat(state(lastUpload)).isEqualTo("FAILED UPLOAD_EXPIRED 0");
        assertThat(state(conversion)).isEqualTo("FAILED STUCK 900");
        assertThat(state(brokenUpload)).isEqualTo("UPLOADING");
        assertThat(slotsUsed("b")).isEqualTo(1);
        assertUsage(2 * RESERVED);
    }

    @Test
    void anAdminVideoChangesNoSlotAndNoCounter() {
        UUID admin = insertUser(ADMIN, 0);
        UUID id = insertReservedVideo(admin);
        jdbc.sql("UPDATE videos SET reserved_seconds = 0").update();
        jdbc.sql("DELETE FROM processing_usage").update();

        clock.now = NOW.plus(Duration.ofDays(1));
        job.run();

        assertThat(state(id)).isEqualTo("FAILED UPLOAD_EXPIRED 0");
        assertThat(slotsUsed(ADMIN)).isZero();
        assertThat(count("processing_usage")).isZero();
    }

    private void startProcessing(UUID id, Instant at) {
        jdbc.sql("UPDATE videos SET status = 'PROCESSING', processing_started_at = :at WHERE id = :id")
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("id", id)
                .update();
    }

    /** Status, reason and charge, without the empty ones. */
    private String state(UUID id) {
        return jdbc.sql("SELECT concat_ws(' ', status, failure_reason, charged_seconds) FROM videos WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }
}
