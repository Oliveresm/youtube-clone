package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * Last video of a page. The id orders the videos created at the same time, so no video is repeated or skipped
 * even if others appear between two pages.
 *
 * @param createdAt with the precision of PostgreSQL, microseconds
 */
record PageCursor(Instant createdAt, UUID id) {

    static PageCursor after(VideoResponse video) {
        return new PageCursor(video.createdAt(), video.id());
    }

    String encode() {
        String text = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt) + "_" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    static PageCursor decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("_", -1);
            long micros = Long.parseLong(parts[0]);
            if (parts.length == 2 && micros >= 0) {
                return new PageCursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), UUID.fromString(parts[1]));
            }
        } catch (IllegalArgumentException e) {
            // Not Base64, not a number or not a UUID: the same answer as below
        }
        throw ApiException.validationFailed(Map.of("cursor", "is not valid"));
    }
}
