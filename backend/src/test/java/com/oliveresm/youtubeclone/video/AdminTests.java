package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

/** Every /admin endpoint. Here because it shares the application and the helpers of the video tests. */
class AdminTests extends VideoTestBase {

    // Access

    @Test
    void onlyTheAdminEntersAndNothingIsRevealed() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        insertUser(OTHER, 0);
        UUID id = insertVideo(owner, VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        List<String> before = reservations();

        List<String[]> requests = new ArrayList<>(List.of(
                new String[] {"GET", "/admin/videos", null},
                new String[] {"GET", "/admin/videos?limit=0", null},
                new String[] {"GET", "/admin/settings", null},
                new String[] {"PUT", "/admin/settings", "{\"uploadsEnabled\": false}"},
                new String[] {"PUT", "/admin/settings", "not json"}));
        for (Object video : List.of(id, UUID.randomUUID(), "not-a-uuid")) {
            requests.add(new String[] {"PUT", "/admin/videos/" + video + "/moderation", "{\"status\": \"REJECTED\"}"});
        }
        for (Object user : List.of(owner, UUID.randomUUID(), "not-a-uuid")) {
            requests.add(new String[] {"PUT", "/admin/users/" + user + "/can-upload", "{\"canUpload\": false}"});
        }

        List<String> forbidden = new ArrayList<>();
        for (String[] request : requests) {
            assertProblem(send(request[0], request[1], null, request[2]), 401, "UNAUTHENTICATED");
            assertProblem(send(request[0], request[1], unverified(ADMIN), request[2]), 403, "EMAIL_NOT_VERIFIED");
            // The owner of the video is not an exception
            for (String uid : List.of(OWNER, OTHER)) {
                HttpResponse<String> response = send(request[0], request[1], token(uid), request[2]);
                assertProblem(response, 403, "FORBIDDEN");
                forbidden.add(response.body());
            }
        }

        assertThat(forbidden).containsOnly(forbidden.get(0));
        assertThat(reservations()).isEqualTo(before);
        assertThat(canUpload(OWNER)).isTrue();
        assertThat(uploadsEnabled()).isTrue();
        verify(files, never()).deleteAll(any());
    }

    // Queue

    @Test
    void theQueueListsReadyVideosOfOneModerationStatus() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (VideoStatus status : VideoStatus.values()) {
            for (ModerationStatus moderation : ModerationStatus.values()) {
                insertVideo(owner, status, moderation, true, NOW);
                if (status != VideoStatus.READY) {
                    insertVideo(owner, status, moderation, false, NOW);
                }
            }
        }
        for (ModerationStatus moderation : ModerationStatus.values()) {
            UUID id = insertVideo(owner, VideoStatus.READY, moderation, false, NOW);

            assertThat(ids(queue("?moderation=" + moderation))).containsExactly(id);
            if (moderation == ModerationStatus.PENDING) {
                assertThat(ids(queue(""))).containsExactly(id);
            }
        }
    }

    @Test
    void eachVideoOfTheQueueIsTheVideoObjectWithOwnerCanUpload() throws Exception {
        UUID allowed = insertVideo(insertUser(OWNER, 0), VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        UUID blocked = insertVideo(
                insertUser(OTHER, 0), VideoStatus.READY, ModerationStatus.PENDING, false, NOW.plusSeconds(1));
        jdbc.sql("UPDATE users SET can_upload = false WHERE firebase_uid = :uid").param("uid", OTHER).update();

        JsonNode items = queue("").get("items");

        for (int i = 0; i < 2; i++) {
            UUID id = i == 0 ? allowed : blocked;
            var expected = json.readValue(get("/videos/" + id, token(ADMIN)).body(), Map.class);
            assertThat(expected).doesNotContainKey("ownerCanUpload");
            @SuppressWarnings("unchecked")
            var withField = new LinkedHashMap<String, Object>(expected);
            withField.put("ownerCanUpload", i == 0);
            assertThat(json.readValue(items.get(i).toString(), Map.class)).isEqualTo(withField);
        }
    }

    @Test
    void noOtherEndpointReturnsOwnerCanUpload() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        List<HttpResponse<String>> responses = new ArrayList<>();
        for (String uid : List.of(OWNER, OTHER, ADMIN)) {
            responses.add(get("/videos", token(uid)));
            responses.add(get("/videos/" + id, token(uid)));
            responses.add(get("/me/videos", token(uid)));
            responses.add(get("/me", token(uid)));
        }
        responses.add(get("/videos", null));
        responses.add(get("/videos/" + id, null));
        responses.add(patch(id, token(OWNER), "{\"title\": \"New\"}"));
        responses.add(create(token(OWNER)));
        responses.add(moderate(id, "APPROVED"));

        assertThat(responses).allSatisfy(response -> {
            assertThat(response.statusCode()).as(response.body()).isBetween(200, 201);
            assertThat(response.body()).doesNotContain("anUpload");
        });
    }

    @Test
    void theQueueGoesFromOldestToNewestWithoutRepeatingOrSkipping() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        // Inserted from newest to oldest, one microsecond apart, three at each instant
        for (int i = 3; i >= 0; i--) {
            for (int j = 0; j < 3; j++) {
                insertVideo(owner, VideoStatus.READY, ModerationStatus.PENDING, false, NOW.plusNanos(i * 1000L));
            }
        }
        List<UUID> oldestFirst =
                jdbc.sql("SELECT id FROM videos ORDER BY created_at, id").query(UUID.class).list();

        for (int limit : List.of(1, 2, 5, 12)) {
            List<UUID> all = new ArrayList<>();
            String cursor = null;
            do {
                JsonNode page = queue("?limit=" + limit + (cursor == null ? "" : "&cursor=" + cursor));
                assertThat(page.get("items").size()).isBetween(1, limit);
                all.addAll(ids(page));
                cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
            } while (cursor != null);
            assertThat(all).isEqualTo(oldestFirst);
        }
    }

    @Test
    void moderatingTheFirstPageDoesNotMoveTheSecond() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        List<UUID> videos = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            videos.add(insertVideo(
                    owner, VideoStatus.READY, ModerationStatus.PENDING, false, NOW.plusSeconds(i)));
        }
        JsonNode first = queue("?limit=2");
        for (UUID id : ids(first)) {
            assertThat(moderate(id, "APPROVED").statusCode()).isEqualTo(200);
        }

        JsonNode second = queue("?limit=2&cursor=" + first.get("nextCursor").asString());

        assertThat(ids(second)).isEqualTo(videos.subList(2, 4));
        assertThat(second.get("nextCursor").isNull()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "moderation, OTHER", "moderation, approved", "moderation, 1", "limit, 0", "limit, 51", "limit, x", "cursor, abc"
    })
    void rejectsInvalidParameters(String name, String value) throws Exception {
        assertInvalid(get("/admin/videos?" + name + "=" + value, token(ADMIN)), name);
    }

    // Moderation

    @ParameterizedTest
    @CsvSource({"PENDING, APPROVED", "PENDING, REJECTED", "APPROVED, REJECTED"})
    void theAdminDecides(ModerationStatus from, ModerationStatus to) throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 2), VideoStatus.READY, from, false, NOW);
        String before = row(id);
        AtomicReference<String> seenByS3 = committedStatusWhenDeleting(id);

        HttpResponse<String> response = moderate(id, to.name());

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(read(response)).isEqualTo(read(get("/videos/" + id, token(ADMIN))));
        assertThat(read(response).get("moderationStatus").asString()).isEqualTo(to.name());
        assertThat(read(response).get("playbackUrl").isNull()).isEqualTo(to == ModerationStatus.REJECTED);
        // Nothing else changes, and the slot is not returned
        assertThat(row(id)).isEqualTo(before.replace("," + from + ",", "," + to + ",")).isNotEqualTo(before);
        assertThat(slotsUsed(OWNER)).isEqualTo(2);
        assertThat(seenByS3.get()).isEqualTo(to == ModerationStatus.REJECTED ? "REJECTED" : null);
        verify(files, times(to == ModerationStatus.REJECTED ? 1 : 0)).deleteAll(any());
    }

    @Test
    void rejectionIsFinal() throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), VideoStatus.READY, ModerationStatus.REJECTED, false, NOW);
        String before = row(id);

        assertProblem(moderate(id, "APPROVED"), 409, "MODERATION_FINAL");

        assertThat(row(id)).isEqualTo(before);
        verify(files, never()).deleteAll(any());
    }

    @ParameterizedTest
    @EnumSource(value = VideoStatus.class, names = "READY", mode = EnumSource.Mode.EXCLUDE)
    void onlyAReadyVideoIsModerated(VideoStatus status) throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (ModerationStatus moderation : ModerationStatus.values()) {
            UUID id = insertVideo(owner, status, moderation, false, NOW);
            String before = row(id);

            // Also when it already has that status, like the videos of the admin
            assertProblem(moderate(id, "APPROVED"), 409, "VIDEO_NOT_READY");
            assertProblem(moderate(id, "REJECTED"), 409, "VIDEO_NOT_READY");

            assertThat(row(id)).isEqualTo(before);
        }
        verify(files, never()).deleteAll(any());
    }

    @Test
    void aDeletedOrUnknownVideoIs404() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        List<Object> videos = new ArrayList<>(List.of(UUID.randomUUID(), "not-a-uuid"));
        for (ModerationStatus moderation : ModerationStatus.values()) {
            videos.add(insertVideo(owner, VideoStatus.READY, moderation, true, NOW));
        }
        for (Object id : videos) {
            assertProblem(moderate(id, "APPROVED"), 404, "NOT_FOUND");
            assertProblem(moderate(id, "REJECTED"), 404, "NOT_FOUND");
        }
        verify(files, never()).deleteAll(any());
    }

    @Test
    void repeatingAnApprovalChangesNothing() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        String before = row(id);

        assertThat(moderate(id, "APPROVED").statusCode()).isEqualTo(200);

        assertThat(row(id)).isEqualTo(before);
        verify(files, never()).deleteAll(any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void repeatingARejectionDeletesTheFilesThatS3Kept(CapturedOutput output) throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));
        doThrow(new IllegalStateException("S3 is down")).doNothing().when(files).deleteAll(id);

        assertThat(moderate(id, "REJECTED").statusCode()).isEqualTo(200);
        assertThat(output.getOut().lines())
                .anyMatch(line -> line.contains("ERROR") && line.contains(id.toString()));
        assertProblem(get("/videos/" + id, null), 404, "NOT_FOUND");
        String before = row(id);

        HttpResponse<String> repeated = moderate(id, "REJECTED");

        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(read(repeated).get("moderationStatus").asString()).isEqualTo("REJECTED");
        assertThat(row(id)).isEqualTo(before).contains(",REJECTED,");
        verify(files, times(2)).deleteAll(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}", "{\"status\": null}", "{\"status\": \"PENDING\"}", "{\"status\": \"approved\"}", "{\"status\": \"\"}",
        "{\"status\": 1}"
    })
    void rejectsAnInvalidDecision(String body) throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), VideoStatus.READY, ModerationStatus.PENDING, false, NOW);
        String before = row(id);

        assertInvalid(send("PUT", "/admin/videos/" + id + "/moderation", token(ADMIN), body), "status");

        assertThat(row(id)).isEqualTo(before);
    }

    @Test
    void theWholeCycle() throws Exception {
        UUID id = createdId(create(token(OWNER)));
        assertProblem(moderate(id, "APPROVED"), 409, "VIDEO_NOT_READY");
        states.processingStarted(id);
        assertThat(ids(queue(""))).isEmpty();
        states.transcodeComplete(id, 612);

        assertThat(ids(queue(""))).containsExactly(id);
        assertThat(publicIds()).isEmpty();
        assertProblem(get("/videos/" + id, null), 404, "NOT_FOUND");

        assertThat(moderate(id, "APPROVED").statusCode()).isEqualTo(200);
        assertThat(ids(queue(""))).isEmpty();
        assertThat(ids(queue("?moderation=APPROVED"))).containsExactly(id);
        assertThat(publicIds()).containsExactly(id);
        assertThat(get("/videos/" + id, null).statusCode()).isEqualTo(200);

        assertThat(moderate(id, "REJECTED").statusCode()).isEqualTo(200);
        assertThat(ids(queue("?moderation=REJECTED"))).containsExactly(id);
        assertThat(publicIds()).isEmpty();
        assertProblem(get("/videos/" + id, null), 404, "NOT_FOUND");
        assertThat(read(get("/videos/" + id, token(OWNER))).get("moderationStatus").asString()).isEqualTo("REJECTED");
        verify(files).deleteAll(id);
        assertThat(slotsUsed(OWNER)).isEqualTo(1);
        assertUsage(612);
    }

    // Users

    @Test
    void blockingAUserStopsTheirNextRequest() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        UUID id = createdId(create(token(OWNER)));

        HttpResponse<String> response = setCanUpload(owner, "{\"canUpload\": false}");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertProblem(create(token(OWNER)), 403, "UPLOAD_NOT_ALLOWED");
        assertProblem(renew(token(OWNER), id), 403, "UPLOAD_NOT_ALLOWED");
        assertThat(create(token(OTHER)).statusCode()).isEqualTo(201);
        // Repeating it changes nothing
        assertThat(setCanUpload(owner, "{\"canUpload\": false}").statusCode()).isEqualTo(204);
        assertThat(canUpload(OWNER)).isFalse();

        assertThat(setCanUpload(owner, "{\"canUpload\": true}").statusCode()).isEqualTo(204);
        assertThat(renew(token(OWNER), id).statusCode()).isEqualTo(200);
    }

    @Test
    void rejectsAnInvalidUserOrValue() throws Exception {
        UUID owner = insertUser(OWNER, 0);

        assertProblem(setCanUpload(UUID.randomUUID(), "{\"canUpload\": false}"), 404, "NOT_FOUND");
        assertProblem(setCanUpload("not-a-uuid", "{\"canUpload\": false}"), 404, "NOT_FOUND");
        assertInvalid(setCanUpload(owner, "{}"), "canUpload");
        assertInvalid(setCanUpload(owner, "{\"canUpload\": null}"), "canUpload");
        assertInvalid(setCanUpload(owner, "{\"canUpload\": \"no\"}"));

        assertThat(canUpload(OWNER)).isTrue();
    }

    // Settings

    @Test
    void theSwitchStopsEveryoneExceptTheAdmin() throws Exception {
        assertThat(get("/admin/settings", token(ADMIN)).body()).isEqualTo("{\"uploadsEnabled\":true}");

        HttpResponse<String> response = send("PUT", "/admin/settings", token(ADMIN), "{\"uploadsEnabled\": false}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"uploadsEnabled\":false}");
        assertThat(get("/admin/settings", token(ADMIN)).body()).isEqualTo(response.body());
        assertProblem(create(token(OWNER)), 503, "UPLOADS_DISABLED");
        assertThat(create(token(ADMIN)).statusCode()).isEqualTo(201);

        send("PUT", "/admin/settings", token(ADMIN), "{\"uploadsEnabled\": true}");
        assertThat(create(token(OWNER)).statusCode()).isEqualTo(201);
    }

    @Test
    void settingsNeedAValue() throws Exception {
        assertInvalid(send("PUT", "/admin/settings", token(ADMIN), "{}"), "uploadsEnabled");
        assertInvalid(send("PUT", "/admin/settings", token(ADMIN), "not json"));
        assertThat(uploadsEnabled()).isTrue();
    }

    // Helpers

    private HttpResponse<String> moderate(Object id, String status) throws Exception {
        return send("PUT", "/admin/videos/" + id + "/moderation", token(ADMIN), "{\"status\": \"" + status + "\"}");
    }

    private HttpResponse<String> setCanUpload(Object user, String body) throws Exception {
        return send("PUT", "/admin/users/" + user + "/can-upload", token(ADMIN), body);
    }

    private JsonNode queue(String query) throws Exception {
        HttpResponse<String> response = get("/admin/videos" + query, token(ADMIN));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return read(response);
    }

    private List<UUID> publicIds() throws Exception {
        return ids(read(get("/videos", null)));
    }

    private static List<UUID> ids(JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(UUID.fromString(item.get("id").asString())));
        return ids;
    }

    private void assertInvalid(HttpResponse<String> response, String... fields) {
        assertProblem(response, 400, "VALIDATION_FAILED");
        assertThat(read(response).get("fieldErrors").propertyNames()).containsExactlyInAnyOrder(fields);
    }

    private boolean canUpload(String uid) {
        return jdbc.sql("SELECT can_upload FROM users WHERE firebase_uid = :uid")
                .param("uid", uid)
                .query(Boolean.class)
                .single();
    }

    private boolean uploadsEnabled() {
        return jdbc.sql("SELECT uploads_enabled FROM app_settings").query(Boolean.class).single();
    }

    /** What another connection reads while the files are deleted, which is only what is already committed. */
    private AtomicReference<String> committedStatusWhenDeleting(UUID id) {
        AtomicReference<String> status = new AtomicReference<>();
        doAnswer(call -> {
            try (Connection connection = DriverManager.getConnection(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    ResultSet row = connection.createStatement().executeQuery(
                            "SELECT moderation_status FROM videos WHERE id = '" + id + "'")) {
                row.next();
                status.set(row.getString(1));
            }
            return null;
        }).when(files).deleteAll(id);
        return status;
    }
}
