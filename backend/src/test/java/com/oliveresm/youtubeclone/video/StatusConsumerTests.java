package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.oliveresm.youtubeclone.TcpProxy;
import com.oliveresm.youtubeclone.TestQueues;
import com.oliveresm.youtubeclone.TestQueues.Queue;
import com.oliveresm.youtubeclone.messaging.StatusConsumer;
import com.oliveresm.youtubeclone.messaging.StatusMessageHandler;
import com.oliveresm.youtubeclone.messaging.StatusQueueProperties;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** The consumer against a real ElasticMQ and PostgreSQL. Its application is closed at the end, to stop it. */
@DirtiesContext
class StatusConsumerTests extends VideoTestBase {

    private static final int VISIBILITY = 1;
    private static final int MAX_RECEIVES = 3;
    private static final Duration LIMIT = Duration.ofSeconds(30);

    /** Read by the consumer of the application. */
    private static final Queue queue = TestQueues.create(VISIBILITY, MAX_RECEIVES);

    @Autowired
    private StatusMessageHandler handler;

    @DynamicPropertySource
    static void consumer(DynamicPropertyRegistry registry) {
        registry.add("app.status-queue.enabled", () -> true);
        registry.add("app.status-queue.url", queue::url);
    }

    // The whole path

    @Test
    void anUploadBecomesAPublicVideo() throws Exception {
        UUID id = createdId(create(token(OWNER)));
        assertUsage(RESERVED);

        queue.send(started(id));
        waitForStatus(id, "PROCESSING");
        assertUsage(RESERVED);

        queue.send(complete(id, 612));
        waitForStatus(id, "READY");
        waitUntilEmpty(queue);
        assertUsage(612);
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertThat(publicVideos()).isEmpty();

        HttpResponse<String> approval =
                send("PUT", "/admin/videos/" + id + "/moderation", token(ADMIN), "{\"status\": \"APPROVED\"}");
        assertThat(approval.statusCode()).as(approval.body()).isEqualTo(200);

        assertThat(publicVideos()).containsExactly(id.toString());
        assertUsage(612);
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertThat(queue.dlqSize()).isZero();
        verify(files, never()).deleteAll(any());
    }

    // Messages

    @Test
    void anErrorMarksTheVideoWithItsReason() {
        UUID id = reserved(OWNER);

        queue.send(error(id, "TOO_LONG"));

        waitForStatus(id, "FAILED");
        waitUntilEmpty(queue);
        assertThat(column(id, "failure_reason")).isEqualTo("TOO_LONG");
        assertUsage(0);
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
    }

    @Test
    void repeatedOutOfOrderAndUnknownMessagesAreDiscarded() {
        int dlq = queue.dlqSize();
        UUID id = reserved(OWNER);
        queue.send(complete(id, 612));
        waitForStatus(id, "READY");
        waitUntilEmpty(queue);
        String before = row(id);

        queue.send(complete(id, 700));
        queue.send(started(id));
        queue.send(error(id, "TRANSCODE_FAILED"));
        UUID unknown = UUID.randomUUID();
        queue.send(started(unknown));
        queue.send(complete(unknown, 612));
        queue.send(error(unknown, "TOO_LONG"));

        waitUntilEmpty(queue);
        assertThat(row(id)).isEqualTo(before);
        assertUsage(612);
        assertThat(queue.dlqSize()).isEqualTo(dlq);
        verify(files, never()).deleteAll(any());
    }

    /** Two workers can have the same video, and one of them can find that its file was replaced. */
    @Test
    void aVideoThatCompletesAfterAnErrorStillNeedsApproval() throws Exception {
        UUID id = reserved(OWNER);
        queue.send(error(id, "INVALID_VIDEO"));
        waitForStatus(id, "FAILED");
        String approve = "{\"status\": \"APPROVED\"}";
        String path = "/admin/videos/" + id + "/moderation";
        // It cannot be approved in advance
        assertThat(send("PUT", path, token(ADMIN), approve).statusCode()).isEqualTo(409);

        queue.send(complete(id, 612));
        waitForStatus(id, "READY");
        waitUntilEmpty(queue);

        assertThat(column(id, "moderation_status")).isEqualTo("PENDING");
        assertThat(publicVideos()).isEmpty();
        assertThat(send("PUT", path, token(ADMIN), approve).statusCode()).isEqualTo(200);
        assertThat(publicVideos()).containsExactly(id.toString());
    }

    @Test
    void unknownFieldsAreAccepted() {
        UUID id = reserved(OWNER);

        queue.send("{\"type\":\"PROCESSING_STARTED\",\"videoId\":\"" + id + "\",\"extra\":{\"a\":1}}");

        waitForStatus(id, "PROCESSING");
        waitUntilEmpty(queue);
    }

    @Test
    void malformedMessagesEndInTheDlqWithoutBlockingTheOthers() {
        int dlq = queue.dlqSize();
        UUID untouched = reserved(OTHER);
        String before = row(untouched);
        List<String> malformed = List.of(
                "not json",
                "[]",
                "null",
                "{}",
                "{\"type\":\"PROCESSING_STARTED\"}",
                "{\"type\":\"PROCESSING_STARTED\",\"videoId\":\"1-1-1-1-1\"}",
                "{\"type\":\"SOMETHING_ELSE\",\"videoId\":\"" + untouched + "\"}",
                "{\"type\":1,\"videoId\":\"" + untouched + "\"}",
                "{\"type\":\"TRANSCODE_COMPLETE\",\"videoId\":\"" + untouched + "\"}",
                complete(untouched, 0),
                complete(untouched, -5),
                "{\"type\":\"TRANSCODE_COMPLETE\",\"videoId\":\"" + untouched + "\",\"durationSeconds\":\"612\"}",
                "{\"type\":\"TRANSCODE_COMPLETE\",\"videoId\":\"" + untouched + "\",\"durationSeconds\":61.5}",
                "{\"type\":\"TRANSCODE_COMPLETE\",\"videoId\":\"" + untouched + "\",\"durationSeconds\":99999999999}",
                "{\"type\":\"TRANSCODE_ERROR\",\"videoId\":\"" + untouched + "\"}",
                error(untouched, "STUCK"),
                error(untouched, "UPLOAD_EXPIRED"),
                error(untouched, "OTHER"));
        UUID good = reserved(OWNER);

        malformed.forEach(queue::send);
        queue.send(started(good));

        waitForStatus(good, "PROCESSING");
        // The good one did not have to wait until the others were out of the way
        assertThat(queue.dlqSize()).isLessThan(dlq + malformed.size());
        await().atMost(LIMIT).until(() -> queue.dlqSize() == dlq + malformed.size());
        waitUntilEmpty(queue);
        assertThat(row(untouched)).isEqualTo(before);
    }

    // Temporary errors

    @Test
    void aMessageThatFailsInTheDatabaseIsTriedAgain() {
        Queue own = TestQueues.create(VISIBILITY, 100);
        UUID id = reserved(OWNER);
        // Its settlement cannot return the time, so the transaction fails
        jdbc.sql("DELETE FROM processing_usage").update();
        String before = row(id);
        StatusConsumer consumer = newConsumer(own.url());
        try {
            consumer.start();
            own.send(complete(id, 612));
            await().during(Duration.ofSeconds(2)).atMost(LIMIT).until(() -> own.size() == 1);
            assertThat(row(id)).isEqualTo(before);

            addUsage("DAY", DAY, RESERVED);
            addUsage("MONTH", MONTH, RESERVED);

            waitForStatus(id, "READY");
            waitUntilEmpty(own);
            assertUsage(612);
            assertThat(own.dlqSize()).isZero();
        } finally {
            consumer.stop();
        }
    }

    @Test
    void theFilesOfADeletedVideoAreTriedAgainWhenS3Fails() {
        UUID id = insertVideo(insertUser(OWNER, 1), VideoStatus.FAILED, ModerationStatus.PENDING, true, NOW);
        int dlq = queue.dlqSize();
        doThrow(new IllegalStateException("S3 is down")).doNothing().when(files).deleteAll(id);

        queue.send(complete(id, 612));

        verify(files, timeout(LIMIT.toMillis()).times(2)).deleteAll(id);
        waitUntilEmpty(queue);
        assertThat(column(id, "status")).isEqualTo("READY");
        assertThat(queue.dlqSize()).isEqualTo(dlq);
    }

    // Files

    @Test
    void completeDeletesAgainTheFilesOfDeletedAndRejectedVideos() {
        UUID owner = insertUser(OWNER, 1);
        UUID failedAndDeleted = insertVideo(owner, VideoStatus.FAILED, ModerationStatus.PENDING, true, NOW);
        UUID deleted = insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, true, NOW);
        UUID rejected = insertVideo(owner, VideoStatus.READY, ModerationStatus.REJECTED, false, NOW);
        UUID visible = insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, false, NOW);
        doNothing().when(files).deleteAll(any());

        for (int i = 0; i < 2; i++) {
            for (UUID id : List.of(failedAndDeleted, deleted, rejected, visible)) {
                queue.send(complete(id, 612));
            }
        }
        // Not a reason to delete anything
        queue.send(started(deleted));
        waitUntilEmpty(queue);

        for (UUID id : List.of(failedAndDeleted, deleted, rejected)) {
            verify(files, times(2)).deleteAll(id);
        }
        verify(files, never()).deleteAll(visible);
    }

    // Several consumers, outages and shutdown: each test has its own queue and consumers

    @Test
    void twoConsumersSettleEachVideoOnce() {
        Queue own = TestQueues.create(30, 5);
        List<UUID> ids = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            UUID id = reserved("user-" + i);
            ids.add(id);
            for (int copy = 0; copy < 3; copy++) {
                messages.add(started(id));
                messages.add(complete(id, 100));
            }
        }
        Collections.shuffle(messages);
        messages.forEach(own::send);
        StatusConsumer first = newConsumer(own.url());
        StatusConsumer second = newConsumer(own.url());
        try {
            first.start();
            second.start();
            waitUntilEmpty(own);
        } finally {
            first.stop();
            second.stop();
        }

        for (UUID id : ids) {
            assertThat(column(id, "status")).isEqualTo("READY");
            assertThat(column(id, "charged_seconds")).isEqualTo("100");
        }
        assertUsage(20 * 100);
        assertThat(own.dlqSize()).isZero();
    }

    @Test
    void recoversAfterAnOutageOfSqs() throws Exception {
        Queue own = TestQueues.create(5, 5);
        UUID before = reserved(OWNER);
        UUID after = reserved(OTHER);
        try (TcpProxy proxy = new TcpProxy(TestQueues.host(), TestQueues.port())) {
            String url = own.url().replace(":" + TestQueues.port() + "/", ":" + proxy.port() + "/");
            StatusConsumer consumer = new StatusConsumer(
                    () -> TestQueues.client("localhost", proxy.port()), handler, jdbc, properties(url));
            try {
                consumer.start();
                own.send(started(before));
                waitForStatus(before, "PROCESSING");

                proxy.cut();
                own.send(started(after));
                Thread.sleep(2000);
                assertThat(column(after, "status")).isEqualTo("UPLOADING");
                assertThat(consumer.isRunning()).isTrue();

                proxy.restore();
                waitForStatus(after, "PROCESSING");
                waitUntilEmpty(own);
            } finally {
                consumer.stop();
            }
        }
    }

    @Test
    void stoppingDoesNotWaitForTheLongPoll() throws Exception {
        Queue own = TestQueues.create(30, 5);
        StatusConsumer consumer = newConsumer(own.url());
        consumer.start();
        Thread.sleep(1500);

        long start = System.nanoTime();
        consumer.stop();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        UUID id = reserved(OWNER);
        own.send(started(id));
        Thread.sleep(1000);
        assertThat(column(id, "status")).isEqualTo("UPLOADING");

        // The test framework of Spring also stops and starts it
        consumer.start();
        try {
            waitForStatus(id, "PROCESSING");
        } finally {
            consumer.stop();
        }
    }

    @Test
    void stoppingFinishesTheMessageInProgress() throws Exception {
        Queue own = TestQueues.create(30, 5);
        UUID current = reserved(OWNER);
        UUID next = reserved(OTHER);
        StatusConsumer consumer = newConsumer(own.url());
        CompletableFuture<Void> stop;
        try (Blocker blocker = new Blocker(postgres, "SELECT 1 FROM videos WHERE id = '" + current + "' FOR UPDATE")) {
            own.send(started(current));
            consumer.start();
            blocker.waitForBlocked(1);
            own.send(started(next));

            stop = CompletableFuture.runAsync(consumer::stop);
            Thread.sleep(1000);
            assertThat(stop).isNotDone();
        }
        stop.get(10, TimeUnit.SECONDS);

        assertThat(column(current, "status")).isEqualTo("PROCESSING");
        // Deleted, and the next one was not started
        assertThat(own.size()).isEqualTo(1);
        assertThat(column(next, "status")).isEqualTo("UPLOADING");
    }

    // Helpers

    private StatusConsumer newConsumer(String url) {
        return new StatusConsumer(
                () -> TestQueues.client(TestQueues.host(), TestQueues.port()), handler, jdbc, properties(url));
    }

    private static StatusQueueProperties properties(String url) {
        return new StatusQueueProperties(url, Duration.ofMillis(100), Duration.ofSeconds(1));
    }

    private UUID reserved(String uid) {
        return insertReservedVideo(insertUser(uid, 1));
    }

    private List<String> publicVideos() throws Exception {
        HttpResponse<String> response = get("/videos", null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        List<String> ids = new ArrayList<>();
        for (JsonNode video : read(response).get("items")) {
            ids.add(video.get("id").asString());
        }
        return ids;
    }

    private String column(UUID id, String name) {
        return jdbc.sql("SELECT " + name + "::text FROM videos WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }

    private void waitForStatus(UUID id, String status) {
        await().atMost(LIMIT).until(() -> column(id, "status").equals(status));
    }

    private static void waitUntilEmpty(Queue queue) {
        await().atMost(LIMIT).until(() -> queue.size() == 0);
    }

    private static String started(UUID id) {
        return "{\"type\":\"PROCESSING_STARTED\",\"videoId\":\"" + id + "\"}";
    }

    private static String complete(UUID id, int seconds) {
        return "{\"type\":\"TRANSCODE_COMPLETE\",\"videoId\":\"" + id + "\",\"durationSeconds\":" + seconds + "}";
    }

    private static String error(UUID id, String reason) {
        return "{\"type\":\"TRANSCODE_ERROR\",\"videoId\":\"" + id + "\",\"reason\":\"" + reason + "\"}";
    }
}
