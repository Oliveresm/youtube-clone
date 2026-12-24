package com.oliveresm.youtubeclone.messaging;

import com.oliveresm.youtubeclone.config.AwsProperties;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@Configuration
@EnableConfigurationProperties(StatusQueueProperties.class)
class MessagingConfig {

    /** Longer than the long poll of 20 s. */
    private static final Duration SQS_TIMEOUT = Duration.ofSeconds(30);

    /** Only the tests turn it off. */
    @Bean
    @ConditionalOnProperty(name = "app.status-queue.enabled", matchIfMissing = true)
    StatusConsumer statusConsumer(
            AwsCredentialsProvider credentials,
            AwsProperties aws,
            StatusQueueProperties queue,
            StatusMessageHandler handler,
            JdbcClient jdbc) {
        return new StatusConsumer(() -> sqsClient(credentials, aws, queue), handler, jdbc, queue);
    }

    private static SqsClient sqsClient(
            AwsCredentialsProvider credentials, AwsProperties aws, StatusQueueProperties queue) {
        return SqsClient.builder()
                .region(Region.of(aws.region()))
                .endpointOverride(queue.endpoint())
                .credentialsProvider(credentials)
                // The consumer decides when to try again, so its pauses limit every call
                .overrideConfiguration(override ->
                        override.apiCallTimeout(SQS_TIMEOUT).retryStrategy(AwsRetryStrategy.doNotRetry()))
                .build();
    }
}
