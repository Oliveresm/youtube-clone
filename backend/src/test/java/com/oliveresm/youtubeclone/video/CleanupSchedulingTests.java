package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.oliveresm.youtubeclone.config.UploadProperties;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** When the job runs. The database is always down, so every run fails. */
class CleanupSchedulingTests {

    private final JdbcClient jdbc = mock(JdbcClient.class);

    private final ApplicationContextRunner base = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class, CleanupScheduling.class, CleanupJob.class)
            .withBean(JdbcClient.class, () -> jdbc)
            .withBean(VideoStateService.class, () -> mock(VideoStateService.class))
            .withBean(Clock.class, Clock::systemUTC);

    /** With the real application.yaml. */
    private final ApplicationContextRunner context =
            base.withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void runsEvery10MinutesStartingAfter10() {
        context.withPropertyValues("app.cleanup.enabled=true").run(app -> {
            assertThat(app.getBean(ScheduledTaskHolder.class).getScheduledTasks())
                    .singleElement()
                    .extracting(ScheduledTask::getTask)
                    .isInstanceOfSatisfying(FixedDelayTask.class, task -> {
                        assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(10));
                        assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(10));
                    });
            CleanupProperties cleanup = app.getBean(CleanupProperties.class);
            assertThat(cleanup.uploadMargin()).isEqualTo(Duration.ofMinutes(10));
            assertThat(cleanup.stuckAfter()).isEqualTo(Duration.ofHours(24));
        });
    }

    @Test
    void waitsBeforeTheFirstRunAndRepeatsEvenIfItFails() {
        when(jdbc.sql(anyString())).thenThrow(new DataAccessResourceFailureException("down"));
        context.withPropertyValues(
                        "app.cleanup.enabled=true", "app.cleanup.initial-delay=2s", "app.cleanup.interval=100ms")
                .run(app -> {
                    Thread.sleep(500);
                    verify(jdbc, never()).sql(anyString());
                    verify(jdbc, timeout(10_000).atLeast(3)).sql(anyString());
                });
    }

    @Test
    void isScheduledUnlessItIsTurnedOff() {
        context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(ScheduledTaskHolder.class));
        // Without the configuration of the tests, which turns it off
        base.withPropertyValues(
                        "app.uploads.slots-per-account=3",
                        "app.uploads.user.max-duration=15m",
                        "app.uploads.user.max-file-size=1GB",
                        "app.uploads.admin.max-duration=60m",
                        "app.uploads.admin.max-file-size=5GB",
                        "app.uploads.daily-limit=120m",
                        "app.uploads.monthly-limit=600m",
                        "app.uploads.permission-expiry=15m",
                        "app.uploads.retry-window=1h",
                        "app.uploads.deadline=2h",
                        "app.cleanup.initial-delay=10m",
                        "app.cleanup.interval=10m",
                        "app.cleanup.upload-margin=10m",
                        "app.cleanup.stuck-after=24h")
                .run(app -> assertThat(app).hasNotFailed().hasSingleBean(ScheduledTaskHolder.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"initial-delay", "interval", "upload-margin", "stuck-after"})
    void doesNotStartWithAnInvalidTime(String name) {
        context.withPropertyValues("app.cleanup." + name + "=0s").run(app -> assertThat(app).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(UploadProperties.class)
    static class TestConfig {}
}
