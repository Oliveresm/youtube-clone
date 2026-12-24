package com.oliveresm.youtubeclone.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.oliveresm.youtubeclone.config.AwsProperties;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;

class MessagingConfigTests {

    private static final String URL = "https://sqs.us-east-1.amazonaws.com/123456789012/status";

    private final ApplicationContextRunner base = new ApplicationContextRunner()
            .withUserConfiguration(MessagingConfig.class)
            .withBean(AwsCredentialsProvider.class, AnonymousCredentialsProvider::create)
            .withBean(AwsProperties.class, () -> new AwsProperties("us-east-1", "test-raw", "test-processed"))
            .withBean(StatusMessageHandler.class, () -> mock(StatusMessageHandler.class))
            // Its answer is null, so the consumer fails before it contacts SQS
            .withBean(JdbcClient.class, () -> mock(JdbcClient.class));

    /** With the real application.yaml. */
    private final ApplicationContextRunner context =
            base.withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void theUrlIsRequiredOutsideTheLocalProfile() {
        context.run(app -> assertThat(app).getFailure().rootCause().hasMessageContaining("STATUS_QUEUE_URL"));
        context.withPropertyValues("app.status-queue.url=" + URL).run(app -> {
            StatusQueueProperties queue = app.getBean(StatusQueueProperties.class);
            assertThat(queue.endpoint()).isEqualTo(URI.create("https://sqs.us-east-1.amazonaws.com/"));
            assertThat(queue.minPause()).isEqualTo(Duration.ofSeconds(1));
            assertThat(queue.maxPause()).isEqualTo(Duration.ofMinutes(1));
        });
    }

    @Test
    void theLocalProfileUsesTheQueueOfCompose() {
        context.withPropertyValues("spring.profiles.active=local")
                .run(app -> assertThat(app.getBean(StatusQueueProperties.class).url())
                        .isEqualTo("http://localhost:9324/000000000000/status"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "app.status-queue.url=",
        "app.status-queue.url=status",
        "app.status-queue.url=https://sqs.us-east-1.amazonaws.com/",
        "app.status-queue.min-pause=0s",
        "app.status-queue.max-pause=500ms"
    })
    void doesNotStartWithAnInvalidValue(String property) {
        context.withPropertyValues("app.status-queue.url=" + URL, property)
                .run(app -> assertThat(app).hasFailed());
    }

    @Test
    void theConsumerRunsUnlessItIsTurnedOff() {
        // Without the configuration of the tests, which turns it off
        ApplicationContextRunner plain = base.withPropertyValues(
                "app.status-queue.url=" + URL, "app.status-queue.min-pause=1s", "app.status-queue.max-pause=1m");

        plain.run(app -> assertThat(app.getBean(StatusConsumer.class).isRunning()).isTrue());
        plain.withPropertyValues("app.status-queue.enabled=false")
                .run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(StatusConsumer.class));
    }
}
