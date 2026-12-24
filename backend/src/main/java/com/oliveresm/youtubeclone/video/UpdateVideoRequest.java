package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Body of {@code PATCH /videos/{id}}. A null field is not changed. */
record UpdateVideoRequest(String title, String description) {

    void validate() {
        Map<String, String> errors = new LinkedHashMap<>();
        if (title != null) {
            VideoText.checkTitle(errors, title);
        }
        if (description != null) {
            VideoText.checkDescription(errors, description);
        }
        if (!errors.isEmpty() || (title == null && description == null)) {
            throw ApiException.validationFailed(errors);
        }
    }
}
