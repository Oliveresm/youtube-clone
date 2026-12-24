package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A video whose files were deleted never ends APPROVED. */
class ModerationConcurrencyTests extends VideoTestBase {

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void approvingAndRejectingAtOnceEndsRejected(boolean approvalFirst) throws Exception {
        insertUser(ADMIN, 0);
        UUID id = insertVideo(insertUser(OWNER, 0), VideoStatus.READY, ModerationStatus.PENDING, false, NOW);

        Future<HttpResponse<String>> first;
        Future<HttpResponse<String>> second;
        // Both are already inside their update, waiting for the same row
        try (Blocker blocker = new Blocker(postgres, "SELECT 1 FROM videos FOR UPDATE")) {
            first = threads.submit(() -> moderate(id, approvalFirst ? "APPROVED" : "REJECTED"));
            blocker.waitForBlocked(1);
            second = threads.submit(() -> moderate(id, approvalFirst ? "REJECTED" : "APPROVED"));
            blocker.waitForBlocked(2);
        }
        HttpResponse<String> approval = (approvalFirst ? first : second).get(20, TimeUnit.SECONDS);
        HttpResponse<String> rejection = (approvalFirst ? second : first).get(20, TimeUnit.SECONDS);

        assertThat(rejection.statusCode()).as(rejection.body()).isEqualTo(200);
        if (approvalFirst) {
            assertThat(approval.statusCode()).as(approval.body()).isEqualTo(200);
        } else {
            assertProblem(approval, 409, "MODERATION_FINAL");
        }
        assertThat(moderation(id)).isEqualTo("REJECTED");
        verify(files).deleteAll(id);
        assertThat(read(get("/videos", null)).get("items").size()).isZero();
    }

    @Test
    void approvingWhileTheFilesAreBeingDeletedIsTooLate() throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        AtomicReference<HttpResponse<String>> approval = new AtomicReference<>();
        doAnswer(call -> {
            // Answers at once: the rejection holds no lock while it waits for S3
            approval.set(threads.submit(() -> moderate(id, "APPROVED")).get(10, TimeUnit.SECONDS));
            return null;
        }).when(files).deleteAll(id);

        assertThat(moderate(id, "REJECTED").statusCode()).isEqualTo(200);

        assertThat(approval.get()).isNotNull();
        assertProblem(approval.get(), 409, "MODERATION_FINAL");
        assertThat(moderation(id)).isEqualTo("REJECTED");
    }

    private HttpResponse<String> moderate(UUID id, String status) throws Exception {
        return send("PUT", "/admin/videos/" + id + "/moderation", token(ADMIN), "{\"status\": \"" + status + "\"}");
    }

    private String moderation(UUID id) {
        return jdbc.sql("SELECT moderation_status FROM videos WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }
}
