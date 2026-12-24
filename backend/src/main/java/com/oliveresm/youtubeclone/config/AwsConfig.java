package com.oliveresm.youtubeclone.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

@Configuration
@EnableConfigurationProperties(AwsProperties.class)
class AwsConfig {

    /** In ECS, the temporary credentials of the task role. They are looked up when first used, not here. */
    @Bean
    @Profile("!local")
    AwsCredentialsProvider awsCredentials() {
        return DefaultCredentialsProvider.builder().build();
    }

    /** Fixed and fake, for local runs and tests. With a session token, like the ones of the task role. */
    @Bean
    @Profile("local")
    AwsCredentialsProvider fakeAwsCredentials() {
        return StaticCredentialsProvider.create(AwsSessionCredentials.create(
                "fake-access-key-id", "fake-secret-access-key", "fake-session-token"));
    }
}
