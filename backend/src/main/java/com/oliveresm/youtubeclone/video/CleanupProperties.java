package com.oliveresm.youtubeclone.video;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Times of the cleanup job (docs/limits-and-abuse.md section 4).
 *
 * @param initialDelay from the start of the application to the first run
 * @param interval from the end of a run to the next one
 * @param uploadMargin how long after its deadline an upload expires
 * @param stuckAfter how long a video can be PROCESSING
 */
@ConfigurationProperties("app.cleanup")
record CleanupProperties(Duration initialDelay, Duration interval, Duration uploadMargin, Duration stuckAfter) {

    CleanupProperties {
        requirePositive(initialDelay, "initial-delay");
        requirePositive(interval, "interval");
        requirePositive(uploadMargin, "upload-margin");
        requirePositive(stuckAfter, "stuck-after");
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.toMillis() < 1) {
            throw new IllegalArgumentException("app.cleanup." + name + " must be positive");
        }
    }
}
