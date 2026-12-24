package com.oliveresm.youtubeclone.messaging;

import java.net.URI;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param url address of the {@code status} queue. Its host is also the SQS endpoint
 * @param minPause wait after the first failure of SQS or the database. It doubles with every failure in a row
 * @param maxPause limit of that wait
 */
@ConfigurationProperties("app.status-queue")
public record StatusQueueProperties(String url, Duration minPause, Duration maxPause) {

    private static final Pattern URL = Pattern.compile("https?://[a-zA-Z0-9.-]+(:\\d+)?/\\d{12}/[a-zA-Z0-9_-]{1,80}");

    public StatusQueueProperties {
        // A missing variable can arrive here as the literal text "${STATUS_QUEUE_URL}"
        if (url == null || !URL.matcher(url).matches()) {
            throw new IllegalArgumentException("STATUS_QUEUE_URL is missing or is not a valid queue URL");
        }
        // Never zero: every call to SQS costs money
        if (minPause == null || minPause.toMillis() < 1) {
            throw new IllegalArgumentException("app.status-queue.min-pause must be positive");
        }
        if (maxPause == null || maxPause.compareTo(minPause) < 0) {
            throw new IllegalArgumentException("app.status-queue.max-pause must not be shorter than min-pause");
        }
    }

    URI endpoint() {
        return URI.create(url).resolve("/");
    }
}
