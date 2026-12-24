package com.oliveresm.youtubeclone.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AuthPropertiesTests {

    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(TestConfig.class);

    @Test
    void nobodyIsAdminWhenTheListIsMissing() {
        context.withPropertyValues("app.auth.firebase-project-id=test-project")
                .run(app -> assertThat(app.getBean(AuthProperties.class).adminFirebaseUids()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", ",", " , "})
    void nobodyIsAdminWhenTheListIsEmpty(String uids) {
        context.withPropertyValues("app.auth.firebase-project-id=test-project", "app.auth.admin-firebase-uids=" + uids)
                .run(app -> assertThat(app.getBean(AuthProperties.class).adminFirebaseUids()).isEmpty());
    }

    @Test
    void adminListIgnoresSpacesAndEmptyEntries() {
        context.withPropertyValues("app.auth.firebase-project-id=test-project", "app.auth.admin-firebase-uids= a , ,b,")
                .run(app -> assertThat(app.getBean(AuthProperties.class).adminFirebaseUids())
                        .containsExactlyInAnyOrder("a", "b"));
    }

    @Test
    void doesNotStartWithoutProjectId() {
        context.withPropertyValues("app.auth.admin-firebase-uids=a")
                .run(app -> assertThat(app).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "${FIREBASE_PROJECT_ID_NOT_SET}", "Not Valid"})
    void doesNotStartWithAnInvalidProjectId(String projectId) {
        context.withPropertyValues("app.auth.firebase-project-id=" + projectId)
                .run(app -> assertThat(app).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(AuthProperties.class)
    static class TestConfig {}
}
