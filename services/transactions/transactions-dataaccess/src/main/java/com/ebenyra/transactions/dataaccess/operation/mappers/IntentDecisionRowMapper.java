package com.ebenyra.transactions.dataaccess.operation.mappers;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.operation.entities.IntentDecisionRow;
import com.ebenyra.transactions.dataaccess.operation.entities.IntentDenialRow;
import com.ebenyra.transactions.domain.core.valueobjects.IntentDenial;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;

/**
 * The verdicts of idempotency keys. A refusal is stored with the HTTP status of its kind. The numbers are a persisted
 * compatibility surface of stored rows; they equal those that the platform answers with for each kind.
 */
public final class IntentDecisionRowMapper {

    private IntentDecisionRowMapper() {}

    public static IntentDenial toDomain(IntentDenialRow row) {
        return new IntentDenial(row.payloadHash(), kind(row.httpStatus()), row.code(), row.message());
    }

    /** @param denial null for an acceptance */
    public static IntentDecisionRow toRow(
            Scope scope, String caller, OperationType type, String key, String hash, Problem denial) {
        return new IntentDecisionRow(
                scope.tenantId(),
                scope.bookId(),
                caller,
                type.name(),
                key,
                hash,
                denial == null ? "ACCEPTED" : "DENIED",
                denial == null ? null : status(denial.kind()),
                denial == null ? null : denial.code(),
                denial == null ? null : denial.getMessage());
    }

    private static int status(ErrorKind kind) {
        return switch (kind) {
            case INVALID -> 400;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case UNAVAILABLE -> 503;
        };
    }

    /** Fails closed on a stored status that no error kind stands for. */
    private static ErrorKind kind(int status) {
        for (ErrorKind kind : ErrorKind.values()) {
            if (status(kind) == status) {
                return kind;
            }
        }
        throw new IllegalArgumentException("No error kind maps to " + status);
    }
}
