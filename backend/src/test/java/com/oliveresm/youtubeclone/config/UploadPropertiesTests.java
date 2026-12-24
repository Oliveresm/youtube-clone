package com.oliveresm.youtubeclone.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

/** Runs against the real application.yaml. */
class UploadPropertiesTests {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(TestConfig.class, AwsConfig.class)
            .withPropertyValues(
                    "app.aws.region=us-east-1", "app.aws.raw-bucket=test-raw", "app.aws.processed-bucket=test-processed");

    @Test
    void defaultsAreTheLimitsOfTheDocuments() {
        context.run(app -> {
            UploadProperties uploads = app.getBean(UploadProperties.class);
            assertThat(uploads.slotsPerAccount()).isEqualTo(3);
            assertThat(uploads.user().maxDuration().toSeconds()).isEqualTo(900);
            assertThat(uploads.user().maxFileSize().toBytes()).isEqualTo(1073741824L);
            assertThat(uploads.admin().maxDuration().toSeconds()).isEqualTo(3600);
            assertThat(uploads.admin().maxFileSize().toBytes()).isEqualTo(5368709120L);
            assertThat(uploads.dailyLimit()).isEqualTo(Duration.ofMinutes(120));
            assertThat(uploads.monthlyLimit()).isEqualTo(Duration.ofMinutes(600));
            assertThat(uploads.permissionExpiry()).isEqualTo(Duration.ofMinutes(15));
            assertThat(uploads.retryWindow()).isEqualTo(Duration.ofHours(1));
            assertThat(uploads.deadline()).isEqualTo(Duration.ofHours(2));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "app.uploads.slots-per-account=0",
        "app.uploads.user.max-duration=0s",
        "app.uploads.admin.max-file-size=0",
        "app.uploads.daily-limit=-1m",
        "app.uploads.deadline=500ms",
        "app.aws.raw-bucket=",
        "app.aws.raw-bucket=${RAW_BUCKET_NOT_SET}",
        "app.aws.processed-bucket=",
        "app.aws.processed-bucket=${PROCESSED_BUCKET_NOT_SET}",
        "app.aws.region="
    })
    void doesNotStartWithAnInvalidValue(String property) {
        context.withPropertyValues(property).run(app -> assertThat(app).hasFailed());
    }

    /** Creating the provider resolves nothing, so this test never looks for real credentials. */
    @Test
    void onlyTheLocalProfileUsesFakeCredentials() {
        context.run(app ->
                assertThat(app.getBean(AwsCredentialsProvider.class)).isInstanceOf(DefaultCredentialsProvider.class));
        context.withPropertyValues("spring.profiles.active=local")
                .run(app -> assertThat(app.getBean(AwsCredentialsProvider.class))
                        .isInstanceOf(StaticCredentialsProvider.class));
    }

    @Configuration
    @EnableConfigurationProperties(UploadProperties.class)
    static class TestConfig {}
}
