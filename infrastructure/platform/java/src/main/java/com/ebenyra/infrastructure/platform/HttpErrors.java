package com.ebenyra.infrastructure.platform;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import org.springframework.http.HttpStatus;

/** The one mapping between error kinds and HTTP statuses, in both directions. */
public final class HttpErrors {

    private HttpErrors() {}

    public static HttpStatus status(ErrorKind kind) {
        return switch (kind) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    /** Fails closed on a status that no kind stands for. */
    public static ErrorKind kind(HttpStatus status) {
        for (ErrorKind kind : ErrorKind.values()) {
            if (status(kind) == status) {
                return kind;
            }
        }
        throw new IllegalArgumentException("No error kind maps to " + status);
    }
}
