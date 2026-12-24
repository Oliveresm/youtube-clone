package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real HTTP and PostgreSQL, with the fake credentials of the local profile and a clock that the tests move. */
@ActiveProfiles("local")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(UploadTestBase.TestClock.class)
abstract class UploadTestBase {

    static final int RESERVED = 900;
    static final Instant NOW = Instant.parse("2026-03-17T10:00:00.123456Z");
    static final LocalDate DAY = LocalDate.of(2026, 3, 17);
    static final LocalDate MONTH = LocalDate.of(2026, 3, 1);
    static final String BUCKET = "test-raw-bucket";

    /** Shared by the subclasses, which also share the application. Testcontainers removes it at the end. */
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    static {
        postgres.start();
    }

    final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    VideoStateService states;

    @Autowired
    TestClock clock;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        FirebaseTokens.configure(registry);
        registry.add("app.aws.region", () -> "us-east-1");
        registry.add("app.aws.raw-bucket", () -> BUCKET);
    }

    @BeforeEach
    void reset() {
        jdbc.sql("TRUNCATE users, videos, processing_usage, events").update();
        jdbc.sql("UPDATE app_settings SET uploads_enabled = true").update();
        clock.now = NOW;
    }

    // Requests

    static String token(String uid) {
        return FirebaseTokens.with(claims -> claims.subject(uid).claim("name", "Name of " + uid));
    }

    static Map<String, Object> body() {
        return Map.of("title", "Mi video", "description", "Hola", "durationSeconds", 612, "sizeBytes", 183500800);
    }

    HttpResponse<String> create(String token) throws Exception {
        return create(token, body());
    }

    HttpResponse<String> create(String token, Object body) throws Exception {
        return post("/videos", token, json.writeValueAsString(body));
    }

    HttpResponse<String> renew(String token, Object video) throws Exception {
        return post("/videos/" + video + "/upload-permission", token, "");
    }

    HttpResponse<String> post(String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode read(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    UUID createdId(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return UUID.fromString(read(response).at("/video/id").asString());
    }

    void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(read(response).get("code").asString()).isEqualTo(code);
        assertThat(read(response).get("status").asInt()).isEqualTo(status);
        assertThat(read(response).get("type").asString()).isEqualTo("about:blank");
    }

    // Data

    UUID insertUser(String uid, int slotsUsed) {
        return jdbc.sql("""
                        INSERT INTO users (firebase_uid, display_name, upload_slots_used)
                        VALUES (:uid, 'Test', :slots) RETURNING id
                        """)
                .param("uid", uid)
                .param("slots", slotsUsed)
                .query(UUID.class)
                .single();
    }

    /** An UPLOADING video of a user who has already taken its slot, with its time in the counters. */
    UUID insertReservedVideo(UUID owner) {
        addUsage("DAY", DAY, RESERVED);
        addUsage("MONTH", MONTH, RESERVED);
        return jdbc.sql("""
                        INSERT INTO videos (owner_id, title, reserved_seconds, reserved_on, created_at)
                        VALUES (:owner, 'Previous', :reserved, :day, :created) RETURNING id
                        """)
                .param("owner", owner)
                .param("reserved", RESERVED)
                .param("day", DAY)
                .param("created", NOW.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    void addUsage(String type, LocalDate start, int seconds) {
        jdbc.sql("""
                        INSERT INTO processing_usage AS usage VALUES (:type, :start, :seconds)
                        ON CONFLICT (period_type, period_start)
                        DO UPDATE SET used_seconds = usage.used_seconds + EXCLUDED.used_seconds
                        """)
                .param("type", type)
                .param("start", start)
                .param("seconds", seconds)
                .update();
    }

    /** 0 if the counter does not exist. */
    int used(String type, LocalDate start) {
        return jdbc.sql("SELECT coalesce(max(used_seconds), 0) FROM processing_usage"
                        + " WHERE period_type = :type AND period_start = :start")
                .param("type", type)
                .param("start", start)
                .query(Integer.class)
                .single();
    }

    void assertUsage(int seconds) {
        assertThat(used("DAY", DAY)).isEqualTo(seconds);
        assertThat(used("MONTH", MONTH)).isEqualTo(seconds);
    }

    int slotsUsed(String uid) {
        return jdbc.sql("SELECT upload_slots_used FROM users WHERE firebase_uid = :uid")
                .param("uid", uid)
                .query(Integer.class)
                .single();
    }

    int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    /** Everything a reservation can change. */
    List<String> reservations() {
        return jdbc.sql("""
                        SELECT 'user ' || firebase_uid || ' ' || upload_slots_used FROM users
                        UNION ALL SELECT 'usage ' || u::text FROM processing_usage u
                        UNION ALL SELECT 'video ' || v::text FROM videos v
                        ORDER BY 1
                        """).query(String.class).list();
    }

    /** Stands still until a test moves it. */
    @Primary
    static class TestClock extends Clock {

        volatile Instant now = NOW;

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
