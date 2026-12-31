package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;

/** Runs dev/test-data.sql with psql, as compose.yaml does. */
class TestDataTests extends VideoTestBase {

    private static final String IS_TEST_DATA = "id::text LIKE '5eed0000-%'";

    @Test
    void runningItAgainLeavesTheSameVideos() throws Exception {
        insertUser(OWNER, 0);
        load();
        List<String> first = testVideos();

        UUID seen = jdbc.sql("SELECT id FROM videos WHERE title = 'Una sola vista'").query(UUID.class).single();
        assertThat(view(seen, token(OWNER)).statusCode()).isEqualTo(204);
        assertThat(count("events")).isEqualTo(1);
        jdbc.sql("UPDATE videos SET title = 'Edited' WHERE title = 'Recién publicado'").update();
        jdbc.sql("UPDATE videos SET deleted_at = now() WHERE title = 'Rechazado'").update();
        jdbc.sql("UPDATE users SET can_upload = false WHERE firebase_uid = 'local-test-data'").update();
        load();

        assertThat(testVideos()).isEqualTo(first).hasSize(45);
        assertThat(count("users")).isEqualTo(2);
        assertThat(count("events")).isZero();
        assertThat(jdbc.sql("SELECT bool_and(can_upload) FROM users").query(Boolean.class).single()).isTrue();
    }

    @Test
    void otherVideosAndTheLimitsDoNotChange() throws Exception {
        UUID owner = insertUser(OWNER, 1);
        UUID uploading = insertReservedVideo(owner);
        UUID published = insertPublic(owner);
        assertThat(view(published, token(OWNER)).statusCode()).isEqualTo(204);
        String before = row(uploading) + row(published);

        load();
        load();

        assertThat(row(uploading) + row(published)).isEqualTo(before);
        assertThat(count("events")).isEqualTo(1);
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertUsage(RESERVED);
    }

    @Test
    void theNewestAccountHasAVideoInEveryState() throws Exception {
        insertUser(OTHER, 0);
        jdbc.sql("UPDATE users SET created_at = now() - interval '1 day'").update();
        insertUser(OWNER, 0);
        load();

        assertThat(jdbc.sql("""
                        SELECT DISTINCT concat_ws(' ', status, failure_reason,
                                                  CASE WHEN status = 'READY' THEN moderation_status END)
                          FROM videos JOIN users ON users.id = owner_id WHERE firebase_uid = :uid
                        """).param("uid", OWNER).query(String.class).list())
                .containsExactlyInAnyOrder(
                        "UPLOADING", "PROCESSING", "READY PENDING", "READY APPROVED", "READY REJECTED",
                        "FAILED UPLOAD_EXPIRED", "FAILED TOO_LONG", "FAILED INVALID_VIDEO",
                        "FAILED TRANSCODE_FAILED", "FAILED STUCK");
        assertThat(jdbc.sql("SELECT count(*) FROM videos JOIN users ON users.id = owner_id WHERE firebase_uid = :uid")
                        .param("uid", OTHER).query(Integer.class).single())
                .isZero();
        // Both lists need a second page
        for (String path : List.of("/videos", "/me/videos")) {
            JsonNode page = read(get(path, token(OWNER)));
            assertThat(page.get("items").size()).isEqualTo(20);
            assertThat(page.get("nextCursor").isNull()).isFalse();
        }
    }

    @Test
    void withoutASignedInUserItChangesNothing() throws Exception {
        ExecResult result = run();

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("Nobody has signed in yet");
        assertThat(count("users")).isZero();
        assertThat(count("videos")).isZero();
    }

    private static void load() throws Exception {
        ExecResult result = run();
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    private static ExecResult run() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath("dev/test-data.sql"), "/tmp/test-data.sql");
        return postgres.execInContainer("psql", "-U", postgres.getUsername(), "-d", postgres.getDatabaseName(),
                "-f", "/tmp/test-data.sql");
    }

    /** Everything except the dates, which are relative to the moment of each run. */
    private List<String> testVideos() {
        return jdbc.sql("""
                        SELECT concat_ws('|', id, owner_id, title, description, status, failure_reason,
                                         moderation_status, duration_seconds, view_count, reserved_seconds,
                                         charged_seconds, deleted_at IS NULL)
                          FROM videos WHERE\s""" + IS_TEST_DATA + " ORDER BY id").query(String.class).list();
    }
}
