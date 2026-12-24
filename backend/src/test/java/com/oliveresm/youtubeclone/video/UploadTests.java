package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

class UploadTests extends UploadTestBase {

    private static final String UID = FirebaseTokens.USER_UID;
    private static final String ADMIN = FirebaseTokens.ADMIN_UID;
    private static final long GB = 1L << 30;

    @MockitoSpyBean
    private PresignedPostSigner signer;

    @Autowired
    private LoggingSystem logging;

    // Accepted upload

    @Test
    void createsTheVideoWithItsReservation() throws Exception {
        HttpResponse<String> response = create(token(UID));

        UUID id = createdId(response);
        UUID owner = jdbc.sql("SELECT id FROM users").query(UUID.class).single();
        assertThat(json.readValue(read(response).get("video").toString(), Map.class)).isEqualTo(json.readValue("""
                {"id": "%s", "title": "Mi video", "description": "Hola", "durationSeconds": null, "viewCount": 0,
                 "createdAt": "2026-03-17T10:00:00.123456Z",
                 "owner": {"id": "%s", "displayName": "Name of user-uid", "avatarUrl": null},
                 "playbackUrl": null, "thumbnailUrl": null, "status": "UPLOADING", "failureReason": null,
                 "moderationStatus": "PENDING", "uploadRetryUntil": "2026-03-17T11:00:00.123456Z"}
                """.formatted(id, owner), Map.class));
        assertThat(read(response).propertyNames()).containsExactlyInAnyOrder("video", "upload");
        assertThat(slotsUsed(UID)).isEqualTo(1);
        assertUsage(RESERVED);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM videos
                         WHERE id = :id AND owner_id = :owner AND title = 'Mi video' AND description = 'Hola'
                           AND status = 'UPLOADING' AND moderation_status = 'PENDING'
                           AND reserved_seconds = 900 AND reserved_on = '2026-03-17' AND charged_seconds IS NULL
                           AND created_at = '2026-03-17T10:00:00.123456Z'
                        """).param("id", id).param("owner", owner).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void policyHasExactlyTheConditionsOfTheArchitecture() throws Exception {
        HttpResponse<String> response = create(token(UID));

        assertPolicy(read(response).get("upload"), createdId(response), GB, "900", "20260317T100000Z",
                "2026-03-17T10:15:00");
    }

    @Test
    void reservationUsesTheUtcDay() throws Exception {
        clock.now = Instant.parse("2026-01-31T23:59:59.999999Z");
        createdId(create(token("a")));
        clock.now = Instant.parse("2026-02-01T00:00:00Z");
        createdId(create(token("b")));

        assertThat(used("DAY", LocalDate.of(2026, 1, 31))).isEqualTo(RESERVED);
        assertThat(used("MONTH", LocalDate.of(2026, 1, 1))).isEqualTo(RESERVED);
        assertThat(used("DAY", LocalDate.of(2026, 2, 1))).isEqualTo(RESERVED);
        assertThat(used("MONTH", LocalDate.of(2026, 2, 1))).isEqualTo(RESERVED);
    }

    // Checks of docs/limits-and-abuse.md section 2

    /** Starts with every check failing and fixes them one by one, so each answer also proves the order. */
    @Test
    void checksRunInTheDocumentedOrder() throws Exception {
        UUID user = insertUser(UID, 3);
        UUID previous = insertReservedVideo(user);
        addUsage("DAY", DAY, 7200 - RESERVED);
        jdbc.sql("UPDATE users SET can_upload = false").update();
        jdbc.sql("UPDATE app_settings SET uploads_enabled = false").update();
        Map<String, Object> body = new HashMap<>(
                Map.of("title", " ", "durationSeconds", 901, "sizeBytes", GB + 1));
        String token = token(UID);

        assertRejected(create(null, body), 401, "UNAUTHENTICATED");
        assertRejected(
                create(FirebaseTokens.with(claims -> claims.claim("email_verified", false)), body),
                403, "EMAIL_NOT_VERIFIED");
        assertRejected(create(token, body), 400, "VALIDATION_FAILED");
        body.put("title", "Mi video");
        assertRejected(create(token, body), 503, "UPLOADS_DISABLED");
        jdbc.sql("UPDATE app_settings SET uploads_enabled = true").update();
        assertRejected(create(token, body), 403, "UPLOAD_NOT_ALLOWED");
        jdbc.sql("UPDATE users SET can_upload = true").update();
        assertRejected(create(token, body), 422, "VIDEO_TOO_LONG");
        body.put("durationSeconds", 900);
        assertRejected(create(token, body), 422, "FILE_TOO_LARGE");
        body.put("sizeBytes", GB);
        assertRejected(create(token, body), 409, "UPLOAD_IN_PROGRESS");
        states.processingStarted(previous);
        assertRejected(create(token, body), 429, "UPLOAD_SLOTS_EXHAUSTED");
        jdbc.sql("UPDATE users SET upload_slots_used = 2").update();
        assertRejected(create(token, body), 429, "DEMO_LIMIT_REACHED");
        jdbc.sql("UPDATE processing_usage SET used_seconds = 6300 WHERE period_type = 'DAY'").update();
        createdId(create(token, body));
        assertThat(slotsUsed(UID)).isEqualTo(3);
        assertThat(used("DAY", DAY)).isEqualTo(7200);
    }

    private void assertRejected(HttpResponse<String> response, int status, String code) {
        assertProblem(response, status, code);
        // Only the previous video exists, and its counters did not move
        assertThat(count("videos")).isEqualTo(1);
        assertThat(slotsUsed(UID)).isBetween(2, 3);
        assertThat(used("DAY", DAY)).isEqualTo(7200);
        assertThat(used("MONTH", MONTH)).isEqualTo(RESERVED);
    }

    @Test
    void aRejectedRequestStillCreatesTheUser() throws Exception {
        jdbc.sql("UPDATE app_settings SET uploads_enabled = false").update();

        assertProblem(create(token(UID)), 503, "UPLOADS_DISABLED");

        assertThat(slotsUsed(UID)).isZero();
        assertThat(count("processing_usage")).isZero();
    }

    /** The day is reserved before the month fails, so this also proves the rollback. */
    @Test
    void monthlyBrakeLeavesNothingReserved() throws Exception {
        insertUser(UID, 0);
        addUsage("MONTH", MONTH, 36000 - RESERVED + 1);
        List<String> before = reservations();

        assertProblem(create(token(UID)), 429, "DEMO_LIMIT_REACHED");

        assertThat(reservations()).isEqualTo(before);
    }

    @Test
    void failedSignatureLeavesNothingReserved() throws Exception {
        insertUser(UID, 0);
        List<String> before = reservations();
        doThrow(new IllegalStateException("no credentials")).when(signer).sign(any(), anyLong(), any(), any());

        assertThat(create(token(UID)).statusCode()).isEqualTo(500);

        assertThat(reservations()).isEqualTo(before);
    }

    // Validation

    @Test
    void reportsEveryInvalidField() throws Exception {
        HttpResponse<String> response = create(token(UID), Map.of(
                "title", "a".repeat(101), "description", "a".repeat(2001), "durationSeconds", 0));

        assertProblem(response, 400, "VALIDATION_FAILED");
        assertThat(read(response).get("fieldErrors").propertyNames())
                .containsExactlyInAnyOrder("title", "description", "durationSeconds", "sizeBytes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{", "{\"durationSeconds\": \"long\"}"})
    void rejectsAnUnreadableBody(String body) throws Exception {
        assertProblem(post("/videos", token(UID), body), 400, "VALIDATION_FAILED");
    }

    @Test
    void rejectsTextThatPostgresCannotStore() throws Exception {
        Map<String, Object> body = new HashMap<>(body());
        body.put("title", "a\0b");
        assertProblem(create(token(UID), body), 400, "VALIDATION_FAILED");
    }

    @Test
    void countsCharactersLikeTheDatabaseAndDescriptionIsOptional() throws Exception {
        HttpResponse<String> response = create(token(UID), Map.of(
                "title", "😀".repeat(100), "durationSeconds", 1, "sizeBytes", 1));

        createdId(response);
        assertThat(read(response).at("/video/description").asString()).isEmpty();
    }

    // User creation

    @Test
    void userComesFromTheToken() throws Exception {
        createdId(create(FirebaseTokens.with(claims -> claims
                .claim("name", "😀".repeat(101)).claim("picture", "https://example.com/a.png"))));

        assertThat(jdbc.sql("SELECT display_name FROM users").query(String.class).single())
                .isEqualTo("😀".repeat(100));
        assertThat(jdbc.sql("SELECT avatar_url FROM users").query(String.class).single())
                .isEqualTo("https://example.com/a.png");
    }

    @Test
    void userWithoutNameGetsTheDefault() throws Exception {
        assertThat(read(create(FirebaseTokens.user())).at("/video/owner/displayName").asString())
                .isEqualTo("Usuario");
    }

    // Settlement of a reservation made by the endpoint

    @ParameterizedTest
    @EnumSource(FailureReason.class)
    void onlyAnExpiredUploadReturnsTheSlot(FailureReason reason) throws Exception {
        UUID video = createdId(create(token(UID)));

        switch (reason) {
            case UPLOAD_EXPIRED -> states.uploadExpired(video);
            case STUCK -> {
                states.processingStarted(video);
                states.stuck(video);
            }
            default -> states.transcodeError(video, reason);
        }

        assertThat(slotsUsed(UID)).isEqualTo(reason == FailureReason.UPLOAD_EXPIRED ? 0 : 1);
        boolean charged = reason == FailureReason.STUCK || reason == FailureReason.TRANSCODE_FAILED;
        assertUsage(charged ? RESERVED : 0);
    }

    @Test
    void aNewUploadCanStartWhileThePreviousOneIsProcessing() throws Exception {
        UUID first = createdId(create(token(UID)));
        states.processingStarted(first);
        createdId(create(token(UID)));

        states.transcodeComplete(first, 612);

        assertThat(slotsUsed(UID)).isEqualTo(2);
        assertUsage(612 + RESERVED);
    }

    // Admin

    @Test
    void adminHasNoSlotsNorBrake() throws Exception {
        insertUser(ADMIN, 3);
        blockEverything();
        List<String> usage = usage();

        for (int i = 0; i < 4; i++) {
            HttpResponse<String> response =
                    create(token(ADMIN), Map.of("title", "Largo", "durationSeconds", 3600, "sizeBytes", 5 * GB));
            UUID id = createdId(response);
            assertThat(read(response).at("/video/moderationStatus").asString()).isEqualTo("APPROVED");
            assertPolicy(read(response).get("upload"), id, 5 * GB, "3600", "20260317T100000Z", "2026-03-17T10:15:00");
        }

        assertThat(usage()).isEqualTo(usage);
        assertThat(slotsUsed(ADMIN)).isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM videos WHERE reserved_seconds = 0 AND moderation_status = 'APPROVED'")
                .query(Integer.class).single()).isEqualTo(4);
    }

    @Test
    void adminKeepsTheTechnicalCeilings() throws Exception {
        assertProblem(
                create(token(ADMIN), Map.of("title", "a", "durationSeconds", 3601, "sizeBytes", 1)),
                422, "VIDEO_TOO_LONG");
        assertProblem(
                create(token(ADMIN), Map.of("title", "a", "durationSeconds", 3600, "sizeBytes", 5 * GB + 1)),
                422, "FILE_TOO_LARGE");
        assertThat(count("videos")).isZero();
        assertThat(count("processing_usage")).isZero();
    }

    // New permission

    @Test
    void newPermissionKeepsTheDeadlineAndUsesNoSlot() throws Exception {
        UUID video = createdId(create(token(UID)));
        List<String> before = reservations();
        clock.now = NOW.plus(Duration.ofMinutes(59));

        HttpResponse<String> response = renew(token(UID), video);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(read(response).propertyNames()).containsExactlyInAnyOrder("url", "fields", "expiresAt");
        assertPolicy(read(response), video, GB, "900", "20260317T105900Z", "2026-03-17T11:14:00");
        assertThat(reservations()).isEqualTo(before);
    }

    @Test
    void newPermissionIsOnlyForTheOwner() throws Exception {
        UUID video = createdId(create(token(UID)));

        assertProblem(renew(null, video), 401, "UNAUTHENTICATED");
        assertProblem(renew(token("other"), video), 404, "NOT_FOUND");
        assertProblem(renew(token(ADMIN), video), 403, "FORBIDDEN");
        assertProblem(renew(token(UID), UUID.randomUUID()), 404, "NOT_FOUND");
        assertProblem(renew(token(UID), "not-a-uuid"), 404, "NOT_FOUND");

        states.transcodeComplete(video, 612);
        assertProblem(renew(token("other"), video), 404, "NOT_FOUND");
        jdbc.sql("UPDATE videos SET moderation_status = 'APPROVED'").update();
        assertProblem(renew(token("other"), video), 403, "FORBIDDEN");
        jdbc.sql("UPDATE videos SET deleted_at = now()").update();
        assertProblem(renew(token("other"), video), 404, "NOT_FOUND");
        assertProblem(renew(token(UID), video), 404, "NOT_FOUND");
    }

    @Test
    void newPermissionNeedsTheFirstHour() throws Exception {
        UUID video = createdId(create(token(UID)));

        clock.now = NOW.plus(Duration.ofHours(1)).minusMillis(1);
        assertThat(renew(token(UID), video).statusCode()).isEqualTo(200);
        clock.now = NOW.plus(Duration.ofHours(1));
        assertProblem(renew(token(UID), video), 409, "UPLOAD_WINDOW_CLOSED");
    }

    @Test
    void newPermissionNeedsAnUnfinishedUpload() throws Exception {
        UUID video = createdId(create(token(UID)));

        states.processingStarted(video);
        assertProblem(renew(token(UID), video), 409, "UPLOAD_WINDOW_CLOSED");
        states.transcodeError(video, FailureReason.INVALID_VIDEO);
        assertProblem(renew(token(UID), video), 409, "UPLOAD_WINDOW_CLOSED");
    }

    @Test
    void newPermissionNeedsUploadsAllowed() throws Exception {
        UUID video = createdId(create(token(UID)));
        UUID adminVideo = createdId(create(token(ADMIN)));
        // Also out of time, to prove the order
        clock.now = NOW.plus(Duration.ofHours(1));
        blockEverything();

        assertProblem(renew(token("other"), video), 404, "NOT_FOUND");
        assertProblem(renew(token(UID), video), 503, "UPLOADS_DISABLED");
        jdbc.sql("UPDATE app_settings SET uploads_enabled = true").update();
        assertProblem(renew(token(UID), video), 403, "UPLOAD_NOT_ALLOWED");
        jdbc.sql("UPDATE users SET can_upload = true").update();
        assertProblem(renew(token(UID), video), 409, "UPLOAD_WINDOW_CLOSED");

        clock.now = NOW;
        blockEverything();
        HttpResponse<String> admin = renew(token(ADMIN), adminVideo);
        assertThat(admin.statusCode()).isEqualTo(200);
        assertPolicy(read(admin), adminVideo, 5 * GB, "3600", "20260317T100000Z", "2026-03-17T10:15:00");
    }

    // Logs

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void debugLogsHaveNoSecrets(CapturedOutput output) throws Exception {
        List<String> loggers = List.of("org.springframework", "software.amazon.awssdk", "com.oliveresm");
        String token = token(UID);
        JsonNode created;
        JsonNode renewed;
        loggers.forEach(name -> logging.setLogLevel(name, LogLevel.DEBUG));
        try {
            HttpResponse<String> response = create(token);
            created = read(response).at("/upload/fields");
            renewed = read(renew(token, createdId(response))).get("fields");
        } finally {
            loggers.forEach(name -> logging.setLogLevel(name, null));
        }

        // Proves that Spring logged the response body
        assertThat(output.getAll()).contains("UploadPermission[expiresAt=");
        assertThat(output.getAll()).doesNotContain(
                token, "fake-access-key-id", "fake-secret-access-key", "fake-session-token");
        for (JsonNode fields : List.of(created, renewed)) {
            // Spring shortens long values, so the start is enough to detect them
            assertThat(output.getAll()).doesNotContain(
                    fields.get("policy").asString().substring(0, 40), fields.get("x-amz-signature").asString());
        }
    }

    // Helpers

    private void blockEverything() {
        jdbc.sql("UPDATE app_settings SET uploads_enabled = false").update();
        jdbc.sql("UPDATE users SET can_upload = false").update();
        jdbc.sql("DELETE FROM processing_usage").update();
        addUsage("DAY", DAY, 7200);
        addUsage("MONTH", MONTH, 36000);
    }

    private List<String> usage() {
        return jdbc.sql("SELECT u::text FROM processing_usage u ORDER BY 1").query(String.class).list();
    }

    /** Checks every condition of docs/architecture.md section 8 and repeats the signature on its own. */
    private void assertPolicy(
            JsonNode upload, UUID video, long maxBytes, String maxSeconds, String date, String expiration)
            throws Exception {
        assertThat(upload.get("url").asString()).isEqualTo("https://" + BUCKET + ".s3.us-east-1.amazonaws.com/");
        assertThat(upload.get("expiresAt").asString()).isEqualTo(expiration + "Z");

        Map<String, String> expected = new TreeMap<>(Map.of(
                "key", "raw/" + video + ".mp4",
                "Content-Type", "video/mp4",
                "success_action_status", "201",
                // The creation of the video + 2 h, whenever it is signed
                "x-amz-meta-upload-deadline", Long.toString(Instant.parse("2026-03-17T12:00:00Z").getEpochSecond()),
                "x-amz-meta-max-duration-seconds", maxSeconds,
                "x-amz-algorithm", "AWS4-HMAC-SHA256",
                "x-amz-credential", "fake-access-key-id/20260317/us-east-1/s3/aws4_request",
                "x-amz-date", date,
                "x-amz-security-token", "fake-session-token"));

        Map<String, String> fields = new TreeMap<>();
        upload.get("fields").properties().forEach(field -> fields.put(field.getKey(), field.getValue().asString()));
        String policy = fields.remove("policy");
        String signature = fields.remove("x-amz-signature");
        assertThat(fields).isEqualTo(expected);

        JsonNode decoded = json.readTree(Base64.getDecoder().decode(policy));
        assertThat(decoded.get("expiration").asString()).isEqualTo(expiration + ".000Z");
        Map<String, String> exact = new TreeMap<>();
        int ranges = 0;
        for (JsonNode condition : decoded.get("conditions")) {
            if (condition.isArray()) {
                ranges++;
                assertThat(condition.toString()).isEqualTo("[\"content-length-range\",1," + maxBytes + "]");
            } else {
                condition.properties().forEach(entry ->
                        assertThat(exact.put(entry.getKey(), entry.getValue().asString())).isNull());
            }
        }
        assertThat(ranges).isEqualTo(1);
        assertThat(exact.remove("bucket")).isEqualTo(BUCKET);
        assertThat(exact).isEqualTo(expected);

        byte[] key = "AWS4fake-secret-access-key".getBytes(StandardCharsets.UTF_8);
        for (String part : List.of("20260317", "us-east-1", "s3", "aws4_request", policy)) {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            key = mac.doFinal(part.getBytes(StandardCharsets.UTF_8));
        }
        assertThat(signature).isEqualTo(HexFormat.of().formatHex(key));
    }
}
