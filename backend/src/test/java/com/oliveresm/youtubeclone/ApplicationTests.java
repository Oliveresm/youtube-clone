package com.oliveresm.youtubeclone;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliveresm.youtubeclone.messaging.StatusConsumer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ActiveProfiles("local")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private Flyway flyway;

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void firebase(DynamicPropertyRegistry registry) {
        FirebaseTokens.configure(registry);
    }

    @Test
    void healthIsUpWithoutSignIn() throws Exception {
        HttpResponse<String> response = send(request("/api/actuator/health"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    /** For the health check of the container (docs/architecture.md section 3). */
    @Test
    void livenessIsTheOnlyPublicHealthGroup() throws Exception {
        HttpResponse<String> liveness = send(request("/api/actuator/health/liveness"));

        assertThat(liveness.statusCode()).isEqualTo(200);
        assertThat(liveness.body()).contains("\"status\":\"UP\"");
        assertThat(send(request("/api/actuator/health/readiness")).statusCode()).isEqualTo(401);
    }

    @Test
    void otherActuatorEndpointsAreNotExposed() throws Exception {
        // Signed in, so a 404 means "not exposed" and not "access denied"
        HttpResponse<String> response =
                send(request("/api/actuator/env").header("Authorization", "Bearer " + FirebaseTokens.user()));

        assertThat(response.statusCode()).isEqualTo(404);
    }

    @Test
    void flywayUsesTheApplicationDatabase() {
        assertThat(flyway.info().getInfoResult().database).isEqualTo(postgres.getDatabaseName());
    }

    /** They would change the data of the other tests. */
    @Test
    void theConsumerAndTheCleanupAreOffInTests() {
        assertThat(context.getBeanProvider(StatusConsumer.class).stream()).isEmpty();
        assertThat(context.getBeanProvider(ScheduledTaskHolder.class).stream()).isEmpty();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
