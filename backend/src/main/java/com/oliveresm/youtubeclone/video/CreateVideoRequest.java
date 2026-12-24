package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Body of {@code POST /videos}. The duration and the size are declared by the browser and are not trusted. */
record CreateVideoRequest(String title, String description, Long durationSeconds, Long sizeBytes) {

    private static final int MAX_TITLE = 100;
    private static final int MAX_DESCRIPTION = 2000;

    CreateVideoRequest {
        description = description == null ? "" : description;
    }

    void validate() {
        Map<String, String> errors = new LinkedHashMap<>();
        if (title == null || title.isBlank()) {
            errors.put("title", "must not be blank");
        } else {
            checkText(errors, "title", title, MAX_TITLE);
        }
        checkText(errors, "description", description, MAX_DESCRIPTION);
        checkPositive(errors, "durationSeconds", durationSeconds);
        checkPositive(errors, "sizeBytes", sizeBytes);
        if (!errors.isEmpty()) {
            throw ApiException.validationFailed(errors);
        }
    }

    private static void checkText(Map<String, String> errors, String field, String value, int maxLength) {
        // Counted like PostgreSQL does: an emoji is one character
        if (value.codePointCount(0, value.length()) > maxLength) {
            errors.put(field, "must have at most " + maxLength + " characters");
        } else if (value.indexOf('\0') >= 0) {
            // PostgreSQL cannot store it
            errors.put(field, "must not contain null characters");
        }
    }

    private static void checkPositive(Map<String, String> errors, String field, Long value) {
        if (value == null || value < 1) {
            errors.put(field, "must be greater than 0");
        }
    }
}
