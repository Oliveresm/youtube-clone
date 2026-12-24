package com.oliveresm.youtubeclone.config;

import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration
@EnableConfigurationProperties(AwsProperties.class)
class AwsConfig {

    /** Per call, retries included: a request waits for these calls. */
    private static final Duration S3_TIMEOUT = Duration.ofSeconds(10);

    /** In ECS, the temporary credentials of the task role. They are looked up when first used, not here. */
    @Bean
    @Profile("!local")
    AwsCredentialsProvider awsCredentials() {
        return DefaultCredentialsProvider.builder().build();
    }

    /** The local profile has none, so it cannot contact S3. */
    @Bean
    @Profile("!local")
    S3Client s3Client(AwsCredentialsProvider credentials, AwsProperties properties) {
        return S3Client.builder()
                .region(Region.of(properties.region()))
                .credentialsProvider(credentials)
                .overrideConfiguration(override -> override.apiCallTimeout(S3_TIMEOUT))
                .build();
    }

    /** Fixed and fake, for local runs and tests. With a session token, like the ones of the task role. */
    @Bean
    @Profile("local")
    AwsCredentialsProvider fakeAwsCredentials() {
        return StaticCredentialsProvider.create(AwsSessionCredentials.create(
                "fake-access-key-id", "fake-secret-access-key", "fake-session-token"));
    }
}
