package com.oliveresm.youtubeclone.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;

/** Runs against the real application.yaml, without the environment variables of this computer. */
class DatabasePropertiesTests {

    private static final String URL = "DB_URL=jdbc:postgresql://db.example.com:5432/secret_name";
    private static final String USERNAME = "DB_USERNAME=secret_user";
    private static final String PASSWORD = "DB_PASSWORD=secret_password";

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(app -> app.getEnvironment()
                    .getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(DatabaseConfig.class);

    @Test
    void startsWithTheThreeVariables() {
        context.withPropertyValues(URL, USERNAME, PASSWORD).run(app -> assertThat(app).hasNotFailed());
    }

    @Test
    void localProfileNeedsNoVariable() {
        context.withPropertyValues("spring.profiles.active=local").run(app -> assertThat(app).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DB_URL", "DB_USERNAME", "DB_PASSWORD"})
    void missingVariableIsNamedWithoutShowingValues(String missing) {
        context.withPropertyValues(allExcept(missing)).run(app -> assertFailure(app.getStartupFailure(), missing));
    }

    @ParameterizedTest
    @CsvSource({"DB_URL,''", "DB_URL,secret_url", "DB_USERNAME,''", "DB_PASSWORD,''", "DB_PASSWORD,'  '"})
    void invalidVariableIsNamedWithoutShowingValues(String variable, String value) {
        context.withPropertyValues(allExcept(variable))
                .withPropertyValues(variable + "=" + value)
                .run(app -> assertFailure(app.getStartupFailure(), variable));
    }

    @Test
    void textOfThePropertiesHidesThePassword() {
        assertThat(new DatabaseProperties("jdbc:postgresql://db/name", "user", "secret_password").toString())
                .doesNotContain("secret");
    }

    private static String[] allExcept(String variable) {
        List<String> values = new ArrayList<>(List.of(URL, USERNAME, PASSWORD));
        values.removeIf(value -> value.startsWith(variable + "="));
        return values.toArray(String[]::new);
    }

    private static void assertFailure(Throwable failure, String variable) {
        assertThat(failure).rootCause().hasMessageStartingWith(variable + " is missing");
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            assertThat(cause.toString()).doesNotContain("secret");
        }
    }
}
