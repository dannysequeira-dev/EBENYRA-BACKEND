package com.ebenyra.common.domain.exceptions;

/**
 * A refusal or failure with a stable machine code and a message that is safe to return to a caller.
 * Only an inbound adapter turns the kind into a protocol status.
 */
public class Problem extends RuntimeException {

    private final ErrorKind kind;
    private final String code;
    private final boolean retryable;

    public Problem(ErrorKind kind, String code, String message, boolean retryable) {
        super(message);
        this.kind = kind;
        this.code = code;
        this.retryable = retryable;
    }

    public static Problem invalid(String code, String message) {
        return new Problem(ErrorKind.INVALID, code, message, false);
    }

    public static Problem forbidden() {
        return new Problem(ErrorKind.FORBIDDEN, "FORBIDDEN", "The caller lacks permission", false);
    }

    /** Also used for records outside the caller scope, so that existence is not disclosed. */
    public static Problem notFound() {
        return new Problem(ErrorKind.NOT_FOUND, "NOT_FOUND", "Resource not found", false);
    }

    public static Problem conflict(String code, String message) {
        return new Problem(ErrorKind.CONFLICT, code, message, false);
    }

    public ErrorKind kind() {
        return kind;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}
