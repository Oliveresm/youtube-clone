package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** GET /me. Here because it shares the application and the helpers of the video tests. */
class MeTests extends VideoTestBase {

    @Test
    void createsTheUserAndReturnsTheProfile() throws Exception {
        HttpResponse<String> response = get("/me", profile("Oliver", "https://example.com/a.png"));

        UUID id = jdbc.sql("SELECT id FROM users").query(UUID.class).single();
        assertBody(response, """
                {"id": "%s", "displayName": "Oliver", "avatarUrl": "https://example.com/a.png", "isAdmin": false,
                 "uploads": {"allowed": true, "slotsUsed": 0, "slotsMax": 3,
                             "maxDurationSeconds": 900, "maxFileBytes": 1073741824}}
                """.formatted(id));
    }

    @Test
    void adminHasOtherLimits() throws Exception {
        UUID id = insertUser(ADMIN, 1);
        jdbc.sql("UPDATE users SET can_upload = false").update();
        jdbc.sql("UPDATE app_settings SET uploads_enabled = false").update();

        assertBody(get("/me", token(ADMIN)), """
                {"id": "%s", "displayName": "Name of admin-uid", "avatarUrl": null, "isAdmin": true,
                 "uploads": {"allowed": true, "slotsUsed": 1, "slotsMax": null,
                             "maxDurationSeconds": 3600, "maxFileBytes": 5368709120}}
                """.formatted(id));
    }

    @Test
    void updatesTheProfileFromTheToken() throws Exception {
        get("/me", profile("Before", "https://example.com/a.png"));

        // Any other endpoint leaves it as it was
        get("/me/videos", profile("After", null));
        assertThat(storedProfile()).isEqualTo("Before https://example.com/a.png");

        HttpResponse<String> response = get("/me", profile("After", null));
        assertThat(read(response).get("displayName").asString()).isEqualTo("After");
        assertThat(read(response).get("avatarUrl").isNull()).isTrue();
        assertThat(storedProfile()).isEqualTo("After null");

        get("/me", profile(null, "https://example.com/b.png"));
        assertThat(storedProfile()).isEqualTo("Usuario https://example.com/b.png");

        get("/me", profile("a".repeat(101), null));
        assertThat(storedProfile()).isEqualTo("a".repeat(100) + " null");
        assertThat(count("users")).isEqualTo(1);
    }

    @Test
    void allowedCombinesBothSwitches() throws Exception {
        insertUser(OWNER, 3);
        // Without slots left it is still allowed: slotsUsed tells it
        assertAllowed(true);
        jdbc.sql("UPDATE users SET can_upload = false").update();
        assertAllowed(false);
        jdbc.sql("UPDATE app_settings SET uploads_enabled = false").update();
        assertAllowed(false);
        jdbc.sql("UPDATE users SET can_upload = true").update();
        assertAllowed(false);
    }

    private void assertAllowed(boolean allowed) throws Exception {
        assertThat(read(get("/me", token(OWNER))).at("/uploads/allowed").asBoolean()).isEqualTo(allowed);
    }

    private void assertBody(HttpResponse<String> response, String expected) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(json.readValue(response.body(), Map.class)).isEqualTo(json.readValue(expected, Map.class));
    }

    private String storedProfile() {
        return jdbc.sql("SELECT display_name || ' ' || coalesce(avatar_url, 'null') FROM users")
                .query(String.class)
                .single();
    }

    private static String profile(String name, String picture) {
        return FirebaseTokens.with(claims -> claims.claim("name", name).claim("picture", picture));
    }
}
