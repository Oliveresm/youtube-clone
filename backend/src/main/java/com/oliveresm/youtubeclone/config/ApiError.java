package com.oliveresm.youtubeclone.config;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Error codes of docs/api-contract.md section 1. The name of each constant is its {@code code}. */
public enum ApiError {
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "The request is not valid."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "A valid sign-in is required."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "You are not allowed to do this."),
    EMAIL_NOT_VERIFIED(HttpStatus.FORBIDDEN, "A Google account with a verified email is required."),
    UPLOAD_NOT_ALLOWED(HttpStatus.FORBIDDEN, "This account cannot upload videos."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "It does not exist."),
    UPLOAD_IN_PROGRESS(HttpStatus.CONFLICT, "Another upload of this account is not finished."),
    UPLOAD_WINDOW_CLOSED(HttpStatus.CONFLICT, "This upload can no longer be retried."),
    VIDEO_NOT_FINISHED(HttpStatus.CONFLICT, "This video is still being uploaded or converted."),
    VIDEO_NOT_READY(HttpStatus.CONFLICT, "Only a video that is ready can be moderated."),
    MODERATION_FINAL(HttpStatus.CONFLICT, "A rejected video cannot be approved."),
    VIDEO_TOO_LONG(HttpStatus.UNPROCESSABLE_CONTENT, "The video is too long."),
    FILE_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "The file is too large."),
    UPLOAD_SLOTS_EXHAUSTED(HttpStatus.TOO_MANY_REQUESTS, "This account has used all its uploads."),
    DEMO_LIMIT_REACHED(
            HttpStatus.TOO_MANY_REQUESTS, "The demo has reached its upload limit. Try again later."),
    UPLOADS_DISABLED(HttpStatus.SERVICE_UNAVAILABLE, "Uploads are disabled for now.");

    private final HttpStatus status;
    private final String detail;

    ApiError(HttpStatus status, String detail) {
        this.status = status;
        this.detail = detail;
    }

    ProblemDetail toProblem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("about:blank"));
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", name());
        return problem;
    }
}
