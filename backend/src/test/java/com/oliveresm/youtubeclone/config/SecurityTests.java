package com.oliveresm.youtubeclone.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.FirebaseTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@ActiveProfiles("local")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(SecurityTests.TestEndpoints.class)
class SecurityTests {

    private static final String PUBLIC = "/actuator/health";
    private static final String USER = "/test/user";
    private static final String ADMIN = "/admin/test";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void firebase(DynamicPropertyRegistry registry) {
        FirebaseTokens.configure(registry);
    }

    @Test
    void acceptsAValidToken() throws Exception {
        HttpResponse<String> response = get(USER, FirebaseTokens.user());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("user");
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @Test
    void rejectsARequestWithoutToken() throws Exception {
        HttpResponse<String> response = get(USER, null);

        assertProblem(response, 401, "Unauthorized", "UNAUTHENTICATED");
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @Test
    void unknownPathsAreBlockedByDefault() throws Exception {
        assertUnauthenticated(get("/does-not-exist", null));
        assertThat(get("/does-not-exist", FirebaseTokens.user()).statusCode()).isEqualTo(404);
    }

    @Test
    void rejectsAnExpiredToken() throws Exception {
        assertUnauthenticated(get(USER, expired()));
    }

    @Test
    void rejectsATokenWithoutExpiration() throws Exception {
        assertUnauthenticated(get(USER, FirebaseTokens.with(claims -> claims.expirationTime(null))));
    }

    @Test
    void rejectsAnotherIssuer() throws Exception {
        assertUnauthenticated(get(
                USER,
                FirebaseTokens.with(claims -> claims.issuer("https://securetoken.google.com/other-project"))));
    }

    @Test
    void rejectsAnotherAudience() throws Exception {
        assertUnauthenticated(get(USER, FirebaseTokens.with(claims -> claims.audience("other-project"))));
    }

    @Test
    void rejectsAForgedSignature() throws Exception {
        assertUnauthenticated(get(USER, FirebaseTokens.forged()));
    }

    @Test
    void rejectsAMalformedToken() throws Exception {
        assertUnauthenticated(get(USER, "not-a-token"));
    }

    @Test
    void rejectsAnEmptySubject() throws Exception {
        assertUnauthenticated(get(USER, FirebaseTokens.with(claims -> claims.subject(""))));
    }

    @Test
    void rejectsAnUnverifiedEmail() throws Exception {
        assertEmailNotVerified(get(USER, unverified()));
        assertEmailNotVerified(get(USER, FirebaseTokens.with(claims -> claims.claim("email_verified", null))));
    }

    @Test
    void rejectsAnotherSignInProvider() throws Exception {
        assertEmailNotVerified(get(
                USER,
                FirebaseTokens.with(claims -> claims.claim("firebase", Map.of("sign_in_provider", "password")))));
        assertEmailNotVerified(get(USER, FirebaseTokens.with(claims -> claims.claim("firebase", null))));
    }

    @Test
    void adminCanUseAdminAndUserEndpoints() throws Exception {
        assertThat(get(ADMIN, FirebaseTokens.admin()).statusCode()).isEqualTo(200);
        assertThat(get(USER, FirebaseTokens.admin()).statusCode()).isEqualTo(200);
    }

    @Test
    void adminEndpointsRejectEveryoneElse() throws Exception {
        assertProblem(get(ADMIN, FirebaseTokens.user()), 403, "Forbidden", "FORBIDDEN");
        assertUnauthenticated(get(ADMIN, null));
    }

    @Test
    void adminUidStillNeedsAVerifiedEmail() throws Exception {
        assertEmailNotVerified(get(
                ADMIN,
                FirebaseTokens.with(
                        claims -> claims.subject(FirebaseTokens.ADMIN_UID).claim("email_verified", false))));
    }

    @Test
    void publicEndpointRejectsAnInvalidToken() throws Exception {
        assertUnauthenticated(get(PUBLIC, expired()));
        assertUnauthenticated(get(PUBLIC, FirebaseTokens.forged()));
    }

    @Test
    void publicEndpointTreatsAnUnverifiedAccountAsAVisitor() throws Exception {
        assertThat(get(PUBLIC, null).statusCode()).isEqualTo(200);
        assertThat(get(PUBLIC, unverified()).statusCode()).isEqualTo(200);
    }

    @Test
    void noPasswordUserIsCreated() {
        assertThat(context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
    }

    private static String expired() {
        // Well past the 60 s of clock skew that the decoder tolerates
        return FirebaseTokens.with(claims -> claims
                .issueTime(Date.from(Instant.now().minusSeconds(7200)))
                .expirationTime(Date.from(Instant.now().minusSeconds(3600))));
    }

    private static String unverified() {
        return FirebaseTokens.with(claims -> claims.claim("email_verified", false));
    }

    private void assertUnauthenticated(HttpResponse<String> response) {
        assertProblem(response, 401, "Unauthorized", "UNAUTHENTICATED");
    }

    private void assertEmailNotVerified(HttpResponse<String> response) {
        assertProblem(response, 403, "Forbidden", "EMAIL_NOT_VERIFIED");
    }

    private void assertProblem(HttpResponse<String> response, int status, String title, String code) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));

        Map<?, ?> body = json.readValue(response.body(), Map.class);
        assertThat(body.keySet().stream().map(Object::toString))
                .containsExactlyInAnyOrder("type", "title", "status", "detail", "code");
        assertThat(body.get("type")).isEqualTo("about:blank");
        assertThat(body.get("title")).isEqualTo(title);
        assertThat(body.get("status")).isEqualTo(status);
        assertThat(body.get("code")).isEqualTo(code);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api" + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Exist only in this test. */
    @RestController
    static class TestEndpoints {

        @GetMapping(USER)
        String user() {
            return "user";
        }

        @GetMapping(ADMIN)
        String admin() {
            return "admin";
        }
    }
}
