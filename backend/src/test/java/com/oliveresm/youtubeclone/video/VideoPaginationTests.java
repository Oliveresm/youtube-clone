package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

class VideoPaginationTests extends VideoTestBase {

    @MockitoSpyBean
    private JdbcClient spiedJdbc;

    @ParameterizedTest
    @ValueSource(strings = {"/videos", "/me/videos"})
    void videosCreatedAtTheSameTimeAppearOnce(String path) throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (int i = 0; i < 7; i++) {
            insertPublic(owner);
        }

        assertThat(allPages(path, 2)).isEqualTo(newestFirst()).hasSize(7);
        // Exactly full pages: the last one has no cursor
        assertThat(allPages(path, 7)).hasSize(7);
        assertThat(page(path, 7, null).get("nextCursor").isNull()).isTrue();
    }

    @Test
    void microsecondsAreNotLost() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (int i = 0; i < 5; i++) {
            insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, false, NOW.plusNanos(i * 1000L));
        }

        assertThat(allPages("/videos", 1)).isEqualTo(newestFirst()).hasSize(5);
    }

    @Test
    void videosAddedBetweenPagesDoNotMoveTheRest() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (int i = 0; i < 4; i++) {
            insertPublic(owner);
        }
        List<UUID> before = newestFirst();

        JsonNode first = page("/videos", 2, null);
        insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, false, NOW.plusSeconds(1));
        // The last one of the first page can disappear too
        jdbc.sql("UPDATE videos SET deleted_at = now() WHERE id = :id").param("id", before.get(1)).update();
        JsonNode second = page("/videos", 2, first.get("nextCursor").asString());

        assertThat(ids(first)).isEqualTo(before.subList(0, 2));
        assertThat(ids(second)).isEqualTo(before.subList(2, 4));
        assertThat(second.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void limitIsTwentyByDefaultAndFiftyAtMost() throws Exception {
        UUID owner = insertUser(OWNER, 0);
        for (int i = 0; i < 51; i++) {
            insertPublic(owner);
        }

        assertThat(read(get("/videos", null)).get("items").size()).isEqualTo(20);
        assertThat(page("/videos", 50, null).get("items").size()).isEqualTo(50);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "51", "abc", "1.5", "99999999999"})
    void rejectsAnInvalidLimit(String limit) throws Exception {
        for (String path : List.of("/videos", "/me/videos")) {
            HttpResponse<String> response = get(path + "?limit=" + limit, token(OWNER));
            assertProblem(response, 400, "VALIDATION_FAILED");
            assertThat(read(response).get("fieldErrors").propertyNames()).containsExactly("limit");
        }
    }

    @Test
    void rejectsAnInvalidCursor() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String cursor : List.of("", "%25%25", "abc", base64(""), base64("1"), base64("x_" + id), base64("1_x"),
                base64("1_" + id + "_1"), base64("-1_" + id), base64("99999999999999999999_" + id))) {
            for (String path : List.of("/videos", "/me/videos")) {
                HttpResponse<String> response = get(path + "?cursor=" + cursor, token(OWNER));
                assertProblem(response, 400, "VALIDATION_FAILED");
                assertThat(read(response).get("fieldErrors").propertyNames()).containsExactly("cursor");
            }
        }
        // Farthest date that a cursor can carry
        assertThat(get("/videos?cursor=" + base64(Long.MAX_VALUE + "_" + id), null).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/videos", "/me/videos"})
    void queriesDoNotGrowWithTheVideos(String path) throws Exception {
        UUID owner = insertUser(OWNER, 0);
        insertPublic(owner);
        insertPublic(owner);
        long withTwo = queriesOf(path, 2);

        for (int i = 0; i < 18; i++) {
            // The own list can only have one owner
            insertPublic(path.equals("/videos") ? insertUser("uid-" + i, 0) : owner);
        }

        assertThat(queriesOf(path, 20)).isEqualTo(withTwo).isPositive();
    }

    private long queriesOf(String path, int videos) throws Exception {
        clearInvocations(spiedJdbc);
        assertThat(read(get(path, token(OWNER))).get("items").size()).isEqualTo(videos);
        return mockingDetails(spiedJdbc).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("sql"))
                .count();
    }

    /** Order computed by PostgreSQL, which compares UUIDs differently from Java. */
    private List<UUID> newestFirst() {
        return jdbc.sql("SELECT id FROM videos ORDER BY created_at DESC, id DESC").query(UUID.class).list();
    }

    private List<UUID> allPages(String path, int limit) throws Exception {
        List<UUID> ids = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = page(path, limit, cursor);
            assertThat(page.get("items").size()).isBetween(1, limit);
            ids.addAll(ids(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);
        return ids;
    }

    private JsonNode page(String path, int limit, String cursor) throws Exception {
        HttpResponse<String> response =
                get(path + "?limit=" + limit + (cursor == null ? "" : "&cursor=" + cursor), token(OWNER));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return read(response);
    }

    private static List<UUID> ids(JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(UUID.fromString(item.get("id").asString())));
        return ids;
    }

    private static String base64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
