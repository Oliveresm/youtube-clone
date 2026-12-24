package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

class VideoVisibilityTests extends VideoTestBase {

    static Stream<Arguments> everyVideo() {
        List<Arguments> cases = new ArrayList<>();
        for (VideoStatus status : VideoStatus.values()) {
            for (ModerationStatus moderation : ModerationStatus.values()) {
                cases.add(Arguments.of(status, moderation, false));
                cases.add(Arguments.of(status, moderation, true));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0} {1} deleted={2}")
    @MethodSource("everyVideo")
    void eachCallerSeesOnlyWhatIsAllowed(VideoStatus status, ModerationStatus moderation, boolean deleted)
            throws Exception {
        UUID id = insertVideo(insertUser(OWNER, 0), status, moderation, deleted, NOW);
        boolean isPublic = status == VideoStatus.READY && moderation == ModerationStatus.APPROVED && !deleted;
        Map<String, Boolean> sees = new LinkedHashMap<>();
        sees.put(null, isPublic);
        // Even the owner is a visitor without a verified email
        sees.put(unverified(OWNER), isPublic);
        sees.put(token(OTHER), isPublic);
        sees.put(token(OWNER), !deleted);
        sees.put(token(ADMIN), !deleted);

        for (Map.Entry<String, Boolean> caller : sees.entrySet()) {
            String token = caller.getKey();
            HttpResponse<String> one = get("/videos/" + id, token);
            HttpResponse<String> view = view(id, token);
            if (caller.getValue()) {
                assertThat(one.statusCode()).isEqualTo(200);
                assertThat(read(one).get("id").asString()).isEqualTo(id.toString());
                assertThat(view.statusCode()).isEqualTo(204);
            } else {
                assertProblem(one, 404, "NOT_FOUND");
                assertProblem(view, 404, "NOT_FOUND");
            }
            // The public list is the same for everyone, admin included
            assertThat(ids(get("/videos", token))).isEqualTo(isPublic ? List.of(id) : List.of());
        }
        assertThat(ids(get("/me/videos", token(OWNER)))).isEqualTo(deleted ? List.of() : List.of(id));
        assertThat(ids(get("/me/videos", token(OTHER)))).isEmpty();
        assertThat(ids(get("/me/videos", token(ADMIN)))).isEmpty();
        // Visitor, unverified, other, owner and admin; nobody counts in a video that is not public
        assertThat(viewCount(id)).isEqualTo(isPublic ? 5 : 0);
    }

    static Stream<Arguments> everyState() {
        return Stream.of(VideoStatus.values())
                .flatMap(status -> Stream.of(ModerationStatus.values()).map(moderation -> Arguments.of(status, moderation)));
    }

    @ParameterizedTest
    @MethodSource("everyState")
    void fieldsDependOnTheState(VideoStatus status, ModerationStatus moderation) throws Exception {
        UUID owner = insertUser(OWNER, 0);
        UUID id = insertVideo(owner, status, moderation, false, NOW);

        HttpResponse<String> response = get("/videos/" + id, token(OWNER));

        boolean ready = status == VideoStatus.READY;
        boolean playable = ready && moderation != ModerationStatus.REJECTED;
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("id", id.toString());
        expected.put("title", "Title");
        expected.put("description", "Text");
        expected.put("durationSeconds", ready ? 612 : null);
        expected.put("viewCount", 0);
        expected.put("createdAt", "2026-03-17T10:00:00.123456Z");
        Map<String, Object> ownerJson = new LinkedHashMap<>();
        ownerJson.put("id", owner.toString());
        ownerJson.put("displayName", "Test");
        ownerJson.put("avatarUrl", null);
        expected.put("owner", ownerJson);
        expected.put("playbackUrl", playable ? "/videos/" + id + "/master.m3u8" : null);
        expected.put("thumbnailUrl", playable ? "/videos/" + id + "/thumbnail.jpg" : null);
        expected.put("status", status.name());
        expected.put("failureReason", status == VideoStatus.FAILED ? "STUCK" : null);
        expected.put("moderationStatus", moderation.name());
        expected.put("uploadRetryUntil", status == VideoStatus.UPLOADING ? "2026-03-17T11:00:00.123456Z" : null);
        assertThat(json.readValue(response.body(), Map.class)).isEqualTo(expected);
        // Lists return the same shape
        assertThat(read(get("/me/videos", token(OWNER))).get("items").get(0)).isEqualTo(read(response));
    }

    @Test
    void unknownVideosAre404() throws Exception {
        assertProblem(get("/videos/" + UUID.randomUUID(), null), 404, "NOT_FOUND");
        assertProblem(get("/videos/not-a-uuid", null), 404, "NOT_FOUND");
        assertProblem(view(UUID.randomUUID(), null), 404, "NOT_FOUND");
    }

    @Test
    void onlyThreeEndpointsArePublic() throws Exception {
        UUID id = insertPublic(insertUser(OWNER, 0));

        for (String[] endpoint : new String[][] {
            {"GET", "/me"}, {"GET", "/me/videos"}, {"POST", "/videos"}, {"PATCH", "/videos/" + id},
            {"DELETE", "/videos/" + id}, {"POST", "/videos/" + id + "/upload-permission"},
            {"GET", "/videos/" + id + "/views"}, {"GET", "/admin/videos"}
        }) {
            String body = endpoint[0].startsWith("P") ? "{}" : null;
            assertProblem(send(endpoint[0], endpoint[1], null, body), 401, "UNAUTHENTICATED");
            assertProblem(send(endpoint[0], endpoint[1], unverified(OWNER), body), 403, "EMAIL_NOT_VERIFIED");
        }
        for (String[] endpoint : new String[][] {
            {"GET", "/videos"}, {"GET", "/videos/" + id}, {"POST", "/videos/" + id + "/views"}
        }) {
            assertProblem(send(endpoint[0], endpoint[1], FirebaseTokens.forged(), null), 401, "UNAUTHENTICATED");
        }
    }

    private List<UUID> ids(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        List<UUID> ids = new ArrayList<>();
        for (JsonNode item : read(response).get("items")) {
            ids.add(UUID.fromString(item.get("id").asString()));
        }
        return ids;
    }
}
