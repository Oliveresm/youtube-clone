package com.oliveresm.youtubeclone.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;

class AwsConfigTests {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(AwsConfig.class)
            .withPropertyValues(
                    "app.aws.region=us-east-1", "app.aws.raw-bucket=test-raw", "app.aws.processed-bucket=test-processed");

    /** Creating the client neither looks for credentials nor contacts AWS. */
    @Test
    void s3ClientExistsOnlyOutsideTheLocalProfile() {
        context.run(app -> assertThat(app).hasSingleBean(S3Client.class));
        context.withPropertyValues("spring.profiles.active=local")
                .run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(S3Client.class));
    }

    @Test
    void processedBucketIsRequired() {
        context.withPropertyValues("app.aws.processed-bucket=${PROCESSED_BUCKET}")
                .run(app -> assertThat(app).getFailure().rootCause().hasMessageContaining("PROCESSED_BUCKET"));
    }
}
