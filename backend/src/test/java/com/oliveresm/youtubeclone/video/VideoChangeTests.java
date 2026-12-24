package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** PATCH and DELETE. */
class VideoChangeTests extends VideoTestBase {

    private static final String BODY = "{\"title\": \"New\"}";

    // PATCH

    @ParameterizedTest
    @CsvSource({
        "UPLOADING, PENDING", "PROCESSING, PENDING", "FAILED, PENDING",
        "READY, PENDING", "READY, APPROVED", "READY, REJECTED"
    })
    void ownerEditsInAnyStateWithoutChangingTheModeration(VideoStatus status, ModerationStatus moderation)
            throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), status, moderation, false, NOW);
        String before = row(id);

        HttpResponse<String> response =
                patch(id, token(OWNER), "{\"title\": \"New\", \"description\": \"Other\"}");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(read(response).get("title").asString()).isEqualTo("New");
        assertThat(read(response).get("description").asString()).isEqualTo("Other");
        assertThat(read(response).get("moderationStatus").asString()).isEqualTo(moderation.name());
        assertThat(row(id)).isEqualTo(before.replace(",Title,Text,", ",New,Other,")).isNotEqualTo(before);
    }

    @Test
    void aFieldThatIsNotSentDoesNotChange() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));

        assertThat(patch(id, token(OWNER), BODY).statusCode()).isEqualTo(200);
        assertThat(row(id)).contains(",New,Text,");
        assertThat(patch(id, token(OWNER), "{\"title\": null, \"description\": \"\"}").statusCode()).isEqualTo(200);
        assertThat(row(id)).contains(",New,\"\",");
    }

    @Test
    void rejectsInvalidText() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        String before = row(id);

        assertInvalid(id, "{\"title\": \" \"}", "title");
        assertInvalid(id, json.writeValueAsString(Map.of("title", "a".repeat(101))), "title");
        assertInvalid(id, json.writeValueAsString(Map.of("description", "a".repeat(2001))), "description");
        assertInvalid(id, "{\"title\": \"\", \"description\": \"\\u0000\"}", "title", "description");
        assertInvalid(id, "{}");
        assertInvalid(id, "not json");

        assertThat(row(id)).isEqualTo(before);
    }

    private void assertInvalid(UUID id, String body, String... fields) throws Exception {
        HttpResponse<String> response = patch(id, token(OWNER), body);
        assertProblem(response, 400, "VALIDATION_FAILED");
        assertThat(read(response).get("fieldErrors").propertyNames()).containsExactlyInAnyOrder(fields);
    }

    @Test
    void onlyTheOwnerEdits() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        UUID visible = insertPublic(owner);
        UUID hidden = insertVideo(owner, VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        UUID deleted = insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, true, NOW);

        assertProblem(patch(visible, token(OTHER), BODY), 403, "FORBIDDEN");
        assertProblem(patch(visible, token(ADMIN), BODY), 403, "FORBIDDEN");
        assertProblem(patch(hidden, token(OTHER), BODY), 404, "NOT_FOUND");
        assertProblem(patch(hidden, token(ADMIN), BODY), 403, "FORBIDDEN");
        assertProblem(patch(deleted, token(OWNER), BODY), 404, "NOT_FOUND");
        assertProblem(patch(deleted, token(ADMIN), BODY), 404, "NOT_FOUND");
        assertThat(jdbc.sql("SELECT count(*) FROM videos WHERE title = 'New'").query(Integer.class).single())
                .isZero();
    }

    // DELETE

    @ParameterizedTest
    @CsvSource({"owner-uid, READY", "owner-uid, FAILED", "admin-uid, READY", "admin-uid, FAILED"})
    void ownerAndAdminDeleteAFinishedVideo(String uid, VideoStatus status) throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 2), status, ModerationStatus.APPROVED, false, NOW);
        AtomicBoolean committed = new AtomicBoolean();
        doAnswer(call -> {
            // Another connection sees the deletion only if it is already committed
            try (Connection connection = DriverManager.getConnection(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    ResultSet row = connection.createStatement().executeQuery(
                            "SELECT deleted_at IS NOT NULL FROM videos WHERE id = '" + id + "'")) {
                row.next();
                committed.set(row.getBoolean(1));
            }
            return null;
        }).when(files).deleteAll(id);

        HttpResponse<String> response = delete(id, token(uid));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        verify(files).deleteAll(id);
        assertThat(committed).isTrue();
        assertProblem(get("/videos/" + id, token(OWNER)), 404, "NOT_FOUND");
        assertProblem(get("/videos/" + id, token(ADMIN)), 404, "NOT_FOUND");
        assertProblem(delete(id, token(uid)), 404, "NOT_FOUND");
        verify(files).deleteAll(id);
        // The slot is not returned
        assertThat(slotsUsed(OWNER)).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = VideoStatus.class, names = {"UPLOADING", "PROCESSING"})
    void anUnfinishedVideoCannotBeDeleted(VideoStatus status) throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), status, ModerationStatus.APPROVED, false, NOW);
        String before = row(id);

        assertProblem(delete(id, token(OWNER)), 409, "VIDEO_NOT_FINISHED");
        assertProblem(delete(id, token(ADMIN)), 409, "VIDEO_NOT_FINISHED");
        assertProblem(delete(id, token(OTHER)), 404, "NOT_FOUND");

        assertThat(row(id)).isEqualTo(before);
        verify(files, never()).deleteAll(any());
    }

    @Test
    void nobodyElseDeletes() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        UUID visible = insertPublic(owner);
        UUID hidden = insertVideo(owner, VideoStatus.READY, ModerationStatus.REJECTED, false, NOW);

        assertProblem(delete(visible, token(OTHER)), 403, "FORBIDDEN");
        assertProblem(delete(hidden, token(OTHER)), 404, "NOT_FOUND");
        assertProblem(delete(UUID.randomUUID(), token(ADMIN)), 404, "NOT_FOUND");

        assertThat(jdbc.sql("SELECT count(*) FROM videos WHERE deleted_at IS NULL").query(Integer.class).single())
                .isEqualTo(2);
        verify(files, never()).deleteAll(any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void theVideoStaysDeletedIfS3Fails(CapturedOutput output) throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        doThrow(new IllegalStateException("S3 is down")).when(files).deleteAll(id);

        assertThat(delete(id, token(OWNER)).statusCode()).isEqualTo(204);

        assertProblem(get("/videos/" + id, token(OWNER)), 404, "NOT_FOUND");
        assertThat(read(get("/videos", null)).get("items").size()).isZero();
        assertThat(output.getOut().lines())
                .anyMatch(line -> line.contains("ERROR") && line.contains(id.toString()));
    }
}
