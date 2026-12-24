package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Body of {@code POST /videos}. The duration and the size are declared by the browser and are not trusted. */
record CreateVideoRequest(String title, String description, Long durationSeconds, Long sizeBytes) {

    CreateVideoRequest {
        description = description == null ? "" : description;
    }

    void validate() {
        Map<String, String> errors = new LinkedHashMap<>();
        VideoText.checkTitle(errors, title);
        VideoText.checkDescription(errors, description);
        checkPositive(errors, "durationSeconds", durationSeconds);
        checkPositive(errors, "sizeBytes", sizeBytes);
        if (!errors.isEmpty()) {
            throw ApiException.validationFailed(errors);
        }
    }

    private static void checkPositive(Map<String, String> errors, String field, Long value) {
        if (value == null || value < 1) {
            errors.put(field, "must be greater than 0");
        }
    }
}
