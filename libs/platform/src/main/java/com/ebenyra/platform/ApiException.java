package com.ebenyra.platform;

import com.ebenyra.platform.core.Problem;
import org.springframework.http.HttpStatus;

/**
 * Transitional: the error of code that predates ADR-018. Refactored code throws {@link Problem}.
 * Removed when no service uses it.
 */
public class ApiException extends Problem {

    public ApiException(HttpStatus status, String code, String message, boolean retryable) {
        super(HttpErrors.kind(status), code, message, retryable);
    }

    public static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, false);
    }

    public static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "The caller lacks permission", false);
    }

    /** Also used for records outside the caller scope, so that existence is not disclosed. */
    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource not found", false);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message, false);
    }

    public HttpStatus status() {
        return HttpErrors.status(kind());
    }
}
