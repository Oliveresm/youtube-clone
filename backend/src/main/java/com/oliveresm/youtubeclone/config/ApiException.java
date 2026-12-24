package com.oliveresm.youtubeclone.config;

import java.util.Map;

/** Ends the request with an error of the contract. Rolls back the open transaction, if there is one. */
public class ApiException extends RuntimeException {

    private final ApiError error;
    private final Map<String, String> fieldErrors;

    public ApiException(ApiError error) {
        this(error, Map.of());
    }

    private ApiException(ApiError error, Map<String, String> fieldErrors) {
        super(error.name());
        this.error = error;
        this.fieldErrors = fieldErrors;
    }

    /** @param fieldErrors what is wrong with each field, by its name in the JSON */
    public static ApiException validationFailed(Map<String, String> fieldErrors) {
        return new ApiException(ApiError.VALIDATION_FAILED, fieldErrors);
    }

    public ApiError error() {
        return error;
    }

    Map<String, String> fieldErrors() {
        return fieldErrors;
    }
}
