package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/** What each caller gets for a video that is not public is in {@link VideoVisibilityTests}. */
class VideoViewTests extends VideoTestBase {

    @Autowired
    private UploadReservation reservation;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void visitorsOnlyIncreaseTheCounter() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));

        assertNoContent(view(id, null));
        assertNoContent(view(id, null));
        assertNoContent(view(id, unverified(OTHER)));

        assertThat(viewCount(id)).isEqualTo(3);
        assertThat(count("events")).isZero();
        assertThat(count("users")).isEqualTo(1);
    }

    @Test
    void aUserCountsAgainAfterThirtyMinutes() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        String token = token(OTHER);

        assertNoContent(view(id, token));
        clock.now = NOW.plus(Duration.ofMinutes(30)).minusSeconds(1);
        assertNoContent(view(id, token));
        assertThat(viewCount(id)).isEqualTo(1);
        assertThat(count("events")).isEqualTo(1);

        clock.now = NOW.plus(Duration.ofMinutes(30));
        assertNoContent(view(id, token));
        assertThat(viewCount(id)).isEqualTo(2);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM events e JOIN users u ON u.id = e.user_id
                         WHERE e.video_id = :id AND e.event_type = 'VIEW' AND u.firebase_uid = :uid
                        """).param("id", id).param("uid", OTHER).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void theLimitIsPerUserAndVideo() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        UUID first = insertPublic(owner);
        UUID second = insertPublic(owner);
        // Another kind of event is not a view
        jdbc.sql("INSERT INTO events (user_id, video_id, event_type, occurred_at) VALUES (:u, :v, 'LIKE', now())")
                .param("u", owner).param("v", first).update();

        assertNoContent(view(first, token(OWNER)));
        assertNoContent(view(first, token(OTHER)));
        assertNoContent(view(second, token(OTHER)));

        assertThat(viewCount(first)).isEqualTo(2);
        assertThat(viewCount(second)).isEqualTo(1);
    }

    @Test
    void simultaneousViewsOfOneUserCountOnce() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        insertUser(OTHER, 0);
        String token = token(OTHER);

        List<Future<HttpResponse<String>>> requests = new ArrayList<>();
        try (Blocker blocker = new Blocker(postgres, "SELECT 1 FROM videos FOR UPDATE")) {
            for (int i = 0; i < 8; i++) {
                requests.add(threads.submit(() -> view(id, token)));
            }
            blocker.waitForBlocked(8);
        }

        for (Future<HttpResponse<String>> request : requests) {
            assertNoContent(request.get(20, TimeUnit.SECONDS));
        }
        assertThat(viewCount(id)).isEqualTo(1);
        assertThat(count("events")).isEqualTo(1);
    }

    @Test
    void simultaneousVisitorsAreAllCounted() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));

        List<Future<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(threads.submit(() -> view(id, null)));
        }

        for (Future<HttpResponse<String>> request : requests) {
            assertNoContent(request.get(20, TimeUnit.SECONDS));
        }
        assertThat(viewCount(id)).isEqualTo(20);
    }

    /** The reservation holds the user while it waits for the counters. The view needs that user for its event. */
    @Test
    void aViewDoesNotWaitForAReservationOfTheSameUser() throws Exception {
        UUID user = insertUser(OWNER, 0);
        UUID id = insertPublic(user);
        addUsage("DAY", DAY, 0);
        addUsage("MONTH", MONTH, 0);

        Future<?> upload;
        try (Blocker blocker = new Blocker(postgres, "SELECT 1 FROM processing_usage FOR UPDATE")) {
            upload = threads.submit(() -> reservation.reserve(
                    new UploadReservation.NewVideo(UUID.randomUUID(), user, "New", "", NOW)));
            blocker.waitForBlocked(1);

            assertNoContent(threads.submit(() -> view(id, token(OWNER))).get(10, TimeUnit.SECONDS));
            assertThat(upload.isDone()).isFalse();
        }

        upload.get(10, TimeUnit.SECONDS);
        assertThat(viewCount(id)).isEqualTo(1);
        assertUsage(RESERVED);
    }

    /** The view waits for the change and then sees that the video is no longer public. */
    @ParameterizedTest
    @ValueSource(strings = {"deleted_at = now()", "moderation_status = 'REJECTED'"})
    void aViewThatMeetsADeletionOrRejectionIsNotCounted(String change) throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));

        Future<HttpResponse<String>> request;
        try (Blocker blocker = new Blocker(postgres, "UPDATE videos SET " + change)) {
            request = threads.submit(() -> view(id, token(OTHER)));
            blocker.waitForBlocked(1);
            blocker.commit();
        }

        assertProblem(request.get(20, TimeUnit.SECONDS), 404, "NOT_FOUND");
        assertThat(viewCount(id)).isZero();
        assertThat(count("events")).isZero();
    }

    private static void assertNoContent(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
    }
}
