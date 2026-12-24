package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ActiveProfiles("local")
@SpringBootTest
class VideoStateServiceTests {

    private static final int RESERVED = 900;
    /** Used by other videos, so a wrong refund is visible in both directions. */
    private static final int OTHER_USAGE = 1000;
    private static final int SLOTS_USED = 2;
    /** Always in the past, in another month than today. */
    private static final LocalDate RESERVED_ON = LocalDate.of(2025, 3, 17);
    private static final LocalDate RESERVED_MONTH = LocalDate.of(2025, 3, 1);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    private VideoStateService states;

    @Autowired
    private JdbcClient jdbc;

    private UUID owner;

    @DynamicPropertySource
    static void firebase(DynamicPropertyRegistry registry) {
        FirebaseTokens.configure(registry);
    }

    @BeforeEach
    void createOwner() {
        jdbc.sql("TRUNCATE users, videos, processing_usage, events").update();
        owner = jdbc.sql("""
                        INSERT INTO users (firebase_uid, display_name, upload_slots_used)
                        VALUES ('uid', 'Test', :slots) RETURNING id
                        """)
                .param("slots", SLOTS_USED)
                .query(UUID.class)
                .single();
    }

    // Schema

    @Test
    void migrationCreatesOnlyThePhase3Tables() {
        List<String> tables = jdbc.sql("SELECT tablename FROM pg_tables WHERE schemaname = 'public'")
                .query(String.class)
                .list();

        assertThat(tables).containsExactlyInAnyOrder(
                "users", "videos", "processing_usage", "app_settings", "events", "flyway_schema_history");
    }

    // Messages

    @Test
    void normalPathEndsReady() {
        UUID video = reservedVideo();

        assertThat(states.processingStarted(video)).isTrue();
        assertThat(read(video).status()).isEqualTo("PROCESSING");
        assertThat(read(video).processingStartedAt()).isNotNull();
        assertNotSettled(video);

        assertThat(states.transcodeComplete(video, 612)).isTrue();
        assertThat(read(video).status()).isEqualTo("READY");
        assertThat(read(video).durationSeconds()).isEqualTo(612);
        assertThat(read(video).readyAt()).isNotNull();
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void repeatedMessagesAreIgnored() {
        UUID video = reservedVideo();
        assertThat(states.processingStarted(video)).isTrue();
        assertIgnored(video, () -> states.processingStarted(video));

        assertThat(states.transcodeComplete(video, 612)).isTrue();
        assertIgnored(video, () -> states.transcodeComplete(video, 612));
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void repeatedErrorIsIgnoredAndKeepsTheFirstReason() {
        UUID video = reservedVideo();
        assertThat(states.transcodeError(video, FailureReason.TOO_LONG)).isTrue();

        assertIgnored(video, () -> states.transcodeError(video, FailureReason.TOO_LONG));
        assertIgnored(video, () -> states.transcodeError(video, FailureReason.TRANSCODE_FAILED));
        assertSettled(video, 0, SLOTS_USED);
    }

    @Test
    void completeBeforeStartedEndsReady() {
        UUID video = reservedVideo();

        assertThat(states.transcodeComplete(video, 612)).isTrue();
        assertIgnored(video, () -> states.processingStarted(video));
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void errorBeforeStartedStaysFailed() {
        UUID video = reservedVideo();

        assertThat(states.transcodeError(video, FailureReason.INVALID_VIDEO)).isTrue();
        assertIgnored(video, () -> states.processingStarted(video));
        assertThat(read(video).failureReason()).isEqualTo("INVALID_VIDEO");
    }

    @ParameterizedTest
    @EnumSource(FailureReason.class)
    void completeAfterFailedEndsReadyWithoutSettlingAgain(FailureReason reason) {
        UUID video = reservedVideo();
        fail(video, reason);
        int charged = read(video).chargedSeconds();
        int slots = slotsUsed();

        assertThat(states.transcodeComplete(video, 612)).isTrue();

        assertThat(read(video).status()).isEqualTo("READY");
        assertThat(read(video).failureReason()).isNull();
        assertSettled(video, charged, slots);
    }

    @Test
    void readyIsFinal() {
        UUID video = reservedVideo();
        states.transcodeComplete(video, 612);

        assertIgnored(video, () -> states.processingStarted(video));
        assertIgnored(video, () -> states.transcodeComplete(video, 100));
        assertIgnored(video, () -> states.transcodeError(video, FailureReason.TRANSCODE_FAILED));
        assertIgnored(video, () -> states.uploadExpired(video));
        assertIgnored(video, () -> states.stuck(video));
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void unknownVideoIsIgnored() {
        UUID unknown = UUID.randomUUID();

        assertThat(states.processingStarted(unknown)).isFalse();
        assertThat(states.transcodeComplete(unknown, 612)).isFalse();
        assertThat(states.transcodeError(unknown, FailureReason.TOO_LONG)).isFalse();
        assertThat(states.uploadExpired(unknown)).isFalse();
        assertThat(states.stuck(unknown)).isFalse();
    }

    @Test
    void cleanupOutcomesNeedTheirOwnState() {
        UUID uploading = reservedVideo();
        assertIgnored(uploading, () -> states.stuck(uploading));

        states.processingStarted(uploading);
        assertIgnored(uploading, () -> states.uploadExpired(uploading));
        assertThat(slotsUsed()).isEqualTo(SLOTS_USED);
    }

    @ParameterizedTest
    @EnumSource(value = FailureReason.class, names = {"UPLOAD_EXPIRED", "STUCK"})
    void workerCannotReportACleanupReason(FailureReason reason) {
        UUID video = reservedVideo();

        assertThatThrownBy(() -> states.transcodeError(video, reason)).isInstanceOf(IllegalArgumentException.class);
        assertThat(read(video).status()).isEqualTo("UPLOADING");
    }

    // Settlement table. The reservation is from a past month, so every case also checks which counters change

    @Test
    void expiredUploadIsNotChargedAndReleasesTheSlot() {
        UUID video = reservedVideo();
        assertThat(states.uploadExpired(video)).isTrue();
        assertThat(read(video).failureReason()).isEqualTo("UPLOAD_EXPIRED");
        assertSettled(video, 0, SLOTS_USED - 1);
    }

    @ParameterizedTest
    @EnumSource(value = FailureReason.class, names = {"TOO_LONG", "INVALID_VIDEO"})
    void rejectedFileIsNotChargedAndKeepsTheSlot(FailureReason reason) {
        UUID video = reservedVideo();
        fail(video, reason);
        assertThat(read(video).failureReason()).isEqualTo(reason.name());
        assertSettled(video, 0, SLOTS_USED);
    }

    @ParameterizedTest
    @EnumSource(value = FailureReason.class, names = {"TRANSCODE_FAILED", "STUCK"})
    void failedOrStuckConversionIsChargedInFull(FailureReason reason) {
        UUID video = reservedVideo();
        fail(video, reason);
        assertThat(read(video).failureReason()).isEqualTo(reason.name());
        assertSettled(video, RESERVED, SLOTS_USED);
    }

    @Test
    void readyIsNeverChargedMoreThanReserved() {
        UUID video = reservedVideo();
        states.transcodeComplete(video, RESERVED + 100);
        assertThat(read(video).durationSeconds()).isEqualTo(RESERVED + 100);
        assertSettled(video, RESERVED, SLOTS_USED);
    }

    @Test
    void deletingLaterChangesNothing() {
        UUID video = reservedVideo();
        states.transcodeComplete(video, 612);
        jdbc.sql("UPDATE videos SET deleted_at = now() WHERE id = :id").param("id", video).update();

        assertIgnored(video, () -> states.transcodeComplete(video, 612));
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void refundIgnoresTheCountersOfToday() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        createCounter("DAY", today, OTHER_USAGE);
        createCounter("MONTH", today.withDayOfMonth(1), OTHER_USAGE);
        UUID video = reservedVideo();

        states.transcodeComplete(video, 612);

        assertSettled(video, 612, SLOTS_USED);
        assertThat(used("DAY", today)).isEqualTo(OTHER_USAGE);
        assertThat(used("MONTH", today.withDayOfMonth(1))).isEqualTo(OTHER_USAGE);
    }

    @ParameterizedTest
    @EnumSource(FailureReason.class)
    void failedAdminVideoTouchesNoSlotAndNeedsNoCounters(FailureReason reason) {
        UUID video = adminVideo();
        fail(video, reason);
        assertThat(read(video).status()).isEqualTo("FAILED");
        assertAdminSettled(video);
    }

    @Test
    void readyAdminVideoTouchesNoSlotAndNeedsNoCounters() {
        UUID video = adminVideo();
        assertThat(states.transcodeComplete(video, 3600)).isTrue();
        assertThat(read(video).status()).isEqualTo("READY");
        assertAdminSettled(video);
    }

    @Test
    void stateDoesNotChangeWhenTheSettlementFails() {
        UUID video = reservedVideo();
        jdbc.sql("DELETE FROM processing_usage WHERE period_type = 'MONTH'").update();

        assertThatThrownBy(() -> states.uploadExpired(video)).isInstanceOf(IllegalStateException.class);

        assertThat(read(video).status()).isEqualTo("UPLOADING");
        assertThat(read(video).chargedSeconds()).isNull();
        assertThat(slotsUsed()).isEqualTo(SLOTS_USED);
        assertThat(used("DAY", RESERVED_ON)).isEqualTo(OTHER_USAGE + RESERVED);
    }

    // Concurrency

    @Test
    void sameCompleteMessageInTwoThreadsSettlesOnce() throws Exception {
        UUID video = reservedVideo();

        List<Boolean> changed = race(
                video, () -> states.transcodeComplete(video, 612), () -> states.transcodeComplete(video, 612));

        assertThat(changed).containsExactlyInAnyOrder(true, false);
        assertSettled(video, 612, SLOTS_USED);
    }

    @Test
    void sameExpirationInTwoThreadsReleasesOneSlot() throws Exception {
        UUID video = reservedVideo();

        List<Boolean> changed = race(video, () -> states.uploadExpired(video), () -> states.uploadExpired(video));

        assertThat(changed).containsExactlyInAnyOrder(true, false);
        assertSettled(video, 0, SLOTS_USED - 1);
    }

    @Test
    void expirationThatLosesToProcessingStartedKeepsTheSlot() throws Exception {
        UUID video = reservedVideo();

        List<Boolean> changed =
                race(video, () -> states.processingStarted(video), () -> states.uploadExpired(video));

        assertThat(changed).containsExactly(true, false);
        assertThat(read(video).status()).isEqualTo("PROCESSING");
        assertNotSettled(video);
    }

    /**
     * Runs both actions at the same time. The video stays locked until both are waiting for it, so they really
     * compete; the first one gets the lock first.
     */
    private List<Boolean> race(UUID video, Callable<Boolean> first, Callable<Boolean> second) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (Connection blocker = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            statement.execute("SELECT 1 FROM videos WHERE id = '" + video + "' FOR UPDATE");

            Future<Boolean> firstResult = threads.submit(first);
            waitForBlocked(1);
            Future<Boolean> secondResult = threads.submit(second);
            waitForBlocked(2);
            blocker.rollback();

            return List.of(firstResult.get(10, TimeUnit.SECONDS), secondResult.get(10, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }
    }

    private void waitForBlocked(int count) throws InterruptedException {
        Instant limit = Instant.now().plus(Duration.ofSeconds(10));
        while (jdbc.sql("""
                        SELECT count(*) FROM pg_stat_activity
                         WHERE datname = current_database() AND wait_event_type = 'Lock'
                        """).query(Integer.class).single() < count) {
            assertThat(Instant.now()).as("both threads should be waiting for the video").isBefore(limit);
            Thread.sleep(20);
        }
    }

    // Helpers

    /** An UPLOADING video with its counters, as the reservation leaves them. */
    private UUID reservedVideo() {
        createCounter("DAY", RESERVED_ON, OTHER_USAGE + RESERVED);
        createCounter("MONTH", RESERVED_MONTH, OTHER_USAGE + RESERVED);
        return createVideo(RESERVED);
    }

    /** Reserves nothing. No counter exists and the owner has used no slot. */
    private UUID adminVideo() {
        jdbc.sql("UPDATE users SET upload_slots_used = 0").update();
        return createVideo(0);
    }

    private UUID createVideo(int reservedSeconds) {
        return jdbc.sql("""
                        INSERT INTO videos (owner_id, title, reserved_seconds, reserved_on)
                        VALUES (:owner, 'Video', :reserved, :day) RETURNING id
                        """)
                .param("owner", owner)
                .param("reserved", reservedSeconds)
                .param("day", RESERVED_ON)
                .query(UUID.class)
                .single();
    }

    private void createCounter(String type, LocalDate start, int used) {
        jdbc.sql("INSERT INTO processing_usage VALUES (:type, :start, :used)")
                .param("type", type)
                .param("start", start)
                .param("used", used)
                .update();
    }

    private void fail(UUID video, FailureReason reason) {
        boolean changed = switch (reason) {
            case UPLOAD_EXPIRED -> states.uploadExpired(video);
            case STUCK -> states.processingStarted(video) && states.stuck(video);
            default -> states.transcodeError(video, reason);
        };
        assertThat(changed).isTrue();
    }

    private void assertIgnored(UUID video, Callable<Boolean> action) {
        VideoRow before = read(video);
        int slots = slotsUsed();
        try {
            assertThat(action.call()).isFalse();
        } catch (Exception e) {
            throw new AssertionError("An ignored message must not fail", e);
        }
        assertThat(read(video)).isEqualTo(before);
        assertThat(slotsUsed()).isEqualTo(slots);
    }

    private void assertNotSettled(UUID video) {
        assertThat(read(video).chargedSeconds()).isNull();
        assertUsage(RESERVED);
        assertThat(slotsUsed()).isEqualTo(SLOTS_USED);
    }

    private void assertSettled(UUID video, int charged, int slots) {
        assertThat(read(video).chargedSeconds()).isEqualTo(charged);
        assertUsage(charged);
        assertThat(slotsUsed()).isEqualTo(slots);
    }

    private void assertUsage(int seconds) {
        assertThat(used("DAY", RESERVED_ON)).isEqualTo(OTHER_USAGE + seconds);
        assertThat(used("MONTH", RESERVED_MONTH)).isEqualTo(OTHER_USAGE + seconds);
    }

    private void assertAdminSettled(UUID video) {
        assertThat(read(video).chargedSeconds()).isZero();
        assertThat(slotsUsed()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM processing_usage").query(Integer.class).single()).isZero();
    }

    private int used(String type, LocalDate start) {
        return jdbc.sql("SELECT used_seconds FROM processing_usage WHERE period_type = :type AND period_start = :start")
                .param("type", type)
                .param("start", start)
                .query(Integer.class)
                .single();
    }

    private int slotsUsed() {
        return jdbc.sql("SELECT upload_slots_used FROM users WHERE id = :id")
                .param("id", owner)
                .query(Integer.class)
                .single();
    }

    private VideoRow read(UUID video) {
        return jdbc.sql("""
                        SELECT status, failure_reason, duration_seconds, charged_seconds,
                               processing_started_at::text, ready_at::text
                          FROM videos WHERE id = :id
                        """)
                .param("id", video)
                .query(VideoRow.class)
                .single();
    }

    record VideoRow(
            String status,
            String failureReason,
            Integer durationSeconds,
            Integer chargedSeconds,
            String processingStartedAt,
            String readyAt) {}
}
