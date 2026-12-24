package com.oliveresm.youtubeclone.video;

import java.time.Instant;
import java.util.Map;

/**
 * Presigned POST. Whoever has it can upload the file, so it must never be logged.
 *
 * @param fields form fields, to be sent unchanged and before the file
 */
record UploadPermission(String url, Map<String, String> fields, Instant expiresAt) {

    /** Spring logs response bodies at DEBUG level, so the fields are left out. */
    @Override
    public String toString() {
        return "UploadPermission[expiresAt=" + expiresAt + "]";
    }
}
