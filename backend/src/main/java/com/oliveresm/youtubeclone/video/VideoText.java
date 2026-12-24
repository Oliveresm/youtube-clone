package com.oliveresm.youtubeclone.video;

import java.util.Map;

/** Rules of the title and the description, shared by the requests that carry them. */
final class VideoText {

    private static final int MAX_TITLE = 100;
    private static final int MAX_DESCRIPTION = 2000;

    private VideoText() {}

    static void checkTitle(Map<String, String> errors, String title) {
        if (title == null || title.isBlank()) {
            errors.put("title", "must not be blank");
        } else {
            check(errors, "title", title, MAX_TITLE);
        }
    }

    static void checkDescription(Map<String, String> errors, String description) {
        check(errors, "description", description, MAX_DESCRIPTION);
    }

    private static void check(Map<String, String> errors, String field, String value, int maxLength) {
        // Counted like PostgreSQL does: an emoji is one character
        if (value.codePointCount(0, value.length()) > maxLength) {
            errors.put(field, "must have at most " + maxLength + " characters");
        } else if (value.indexOf('\0') >= 0) {
            // PostgreSQL cannot store it
            errors.put(field, "must not contain null characters");
        }
    }
}
