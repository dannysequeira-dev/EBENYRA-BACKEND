package com.ebenyra.infrastructure.platform;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.MoneyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Maps failures to the safe envelope. Internal exception text never reaches a caller. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(Problem.class)
    public ResponseEntity<ApiError> handle(Problem e) {
        return respond(HttpErrors.status(e.kind()), e.code(), e.getMessage(), e.retryable());
    }

    @ExceptionHandler(MoneyException.class)
    public ResponseEntity<ApiError> handle(MoneyException e) {
        return respond(HttpStatus.BAD_REQUEST, e.code(), e.getMessage(), false);
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        MethodArgumentNotValidException.class
    })
    public ResponseEntity<ApiError> handleBadRequest(Exception e) {
        return respond(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request is malformed", false);
    }

    /** A uniqueness guarantee refused a second effect. Retrying cannot change that. */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<ApiError> handleDuplicate(DuplicateKeyException e) {
        LOG.error("A uniqueness guarantee rejected a command");
        return respond(HttpStatus.CONFLICT, "DUPLICATE_EFFECT", "The effect already exists", false);
    }

    @ExceptionHandler(TransientDataAccessException.class)
    public ResponseEntity<ApiError> handleContention(TransientDataAccessException e) {
        LOG.warn("Transient data access failure: {}", e.getClass().getSimpleName());
        return respond(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "Temporarily unavailable", true);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception e) {
        if (e instanceof ErrorResponse framework) {
            HttpStatusCode status = framework.getStatusCode();
            return respond(status, "INVALID_REQUEST", "The request was rejected", false);
        }
        LOG.error("Unhandled failure", e);
        // The outcome of a mutating call is unknown to the caller: they must look it up.
        return respond(HttpStatus.INTERNAL_SERVER_ERROR, "UNKNOWN", "The outcome is unknown", true);
    }

    private static ResponseEntity<ApiError> respond(
            HttpStatusCode status, String code, String message, boolean retryable) {
        ApiError body = new ApiError(code, message, MDC.get(CorrelationFilter.MDC_KEY), retryable);
        return ResponseEntity.status(status).body(body);
    }
}
