package com.oliveresm.youtubeclone.config;

import java.util.Map;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Writes the errors of docs/api-contract.md section 1 that the controllers cause. */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler
    ProblemDetail handle(ApiException exception) {
        ProblemDetail problem = exception.error().toProblem();
        if (exception.error() == ApiError.VALIDATION_FAILED) {
            problem.setProperty("fieldErrors", exception.fieldErrors());
        }
        return problem;
    }

    /** The body is missing, is not JSON or has a value of the wrong type. */
    @ExceptionHandler
    ProblemDetail handle(HttpMessageNotReadableException exception) {
        return handle(ApiException.validationFailed(Map.of()));
    }

    @ExceptionHandler
    ProblemDetail handle(MethodArgumentTypeMismatchException exception) {
        if (exception.getParameter().hasParameterAnnotation(PathVariable.class)) {
            // Nothing can have an id that is not a UUID
            return handle(new ApiException(ApiError.NOT_FOUND));
        }
        return handle(ApiException.validationFailed(Map.of(exception.getName(), "is not valid")));
    }
}
