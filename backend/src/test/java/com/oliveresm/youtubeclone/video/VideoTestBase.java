package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Videos in any state, and a test double of the processed bucket. */
abstract class VideoTestBase extends UploadTestBase {

    static final String OWNER = "owner-uid";
    static final String OTHER = "other-uid";
    static final String ADMIN = FirebaseTokens.ADMIN_UID;

    @MockitoBean
    VideoFiles files;

    HttpResponse<String> get(String path, String token) throws Exception {
        return send("GET", path, token, null);
    }

    HttpResponse<String> patch(Object id, String token, String body) throws Exception {
        return send("PATCH", "/videos/" + id, token, body);
    }

    HttpResponse<String> delete(Object id, String token) throws Exception {
        return send("DELETE", "/videos/" + id, token, null);
    }

    HttpResponse<String> view(Object id, String token) throws Exception {
        return send("POST", "/videos/" + id + "/views", token, null);
    }

    HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(60))
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String unverified(String uid) {
        return FirebaseTokens.with(claims -> claims.subject(uid).claim("email_verified", false));
    }

    UUID insertPublic(UUID owner) {
        return insertVideo(owner, VideoStatus.READY, ModerationStatus.APPROVED, false, NOW);
    }

    /** Settled, so it never blocks another upload. */
    UUID insertVideo(
            UUID owner, VideoStatus status, ModerationStatus moderation, boolean deleted, Instant createdAt) {
        return jdbc.sql("""
                        INSERT INTO videos (owner_id, title, description, status, failure_reason, moderation_status,
                                            duration_seconds, reserved_seconds, charged_seconds, reserved_on,
                                            created_at, deleted_at)
                        VALUES (:owner, 'Title', 'Text', :status, :failure, :moderation, :duration, 0, 0, :day,
                                :created, CASE WHEN :deleted THEN now() END)
                        RETURNING id
                        """)
                .param("owner", owner)
                .param("status", status.name())
                .param("failure", status == VideoStatus.FAILED ? "STUCK" : null)
                .param("moderation", moderation.name())
                .param("duration", status == VideoStatus.READY ? 612 : null)
                .param("day", DAY)
                .param("created", createdAt.atOffset(ZoneOffset.UTC))
                .param("deleted", deleted)
                .query(UUID.class)
                .single();
    }

    /** The whole row, to check that nothing changed. */
    String row(UUID id) {
        return jdbc.sql("SELECT v::text FROM videos v WHERE id = :id").param("id", id).query(String.class).single();
    }

    long viewCount(UUID id) {
        return jdbc.sql("SELECT view_count FROM videos WHERE id = :id").param("id", id).query(Long.class).single();
    }
}
