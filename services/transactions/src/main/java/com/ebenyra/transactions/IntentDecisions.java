package com.ebenyra.transactions;

import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.core.Scope;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The one verdict of each idempotency key of a guarded intent. An acceptance commits together with
 * its operation; a final denial commits alone. The unique key makes them mutually exclusive.
 *
 * <p>A recorded acceptance is never used to skip a protection check: it only exists together with
 * the operation it accepted.
 */
@Repository
public class IntentDecisions {

    private final JdbcClient jdbc;

    public IntentDecisions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Denial(String payloadHash, int status, String code, String message) {

        public ApiException toException() {
            return new ApiException(HttpStatus.valueOf(status), code, message, false);
        }
    }

    public Optional<Denial> findDenial(Scope scope, String caller, OperationType type, String key) {
        return jdbc.sql("""
                        SELECT payload_hash, http_status, code, message FROM intent_decision
                        WHERE tenant_id = :tenant AND book_id = :book AND caller = :caller
                            AND type = :type AND idempotency_key = :key AND outcome = 'DENIED'""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .param("type", type.name())
                .param("key", key)
                .query((row, n) -> new Denial(
                        row.getString("payload_hash"),
                        row.getInt("http_status"),
                        row.getString("code"),
                        row.getString("message")))
                .optional();
    }

    /** Must run in the transaction that inserts the operation. False when the key is decided. */
    public boolean accept(Operation operation) {
        return insert(
                operation.scope(),
                operation.caller(),
                operation.type(),
                operation.idempotencyKey(),
                operation.payloadHash(),
                null);
    }

    /** False when the key was already decided, by an acceptance or an earlier denial. */
    public boolean deny(Scope scope, String caller, OperationType type, String key, String hash, ApiException denial) {
        return insert(scope, caller, type, key, hash, denial);
    }

    private boolean insert(
            Scope scope, String caller, OperationType type, String key, String hash, ApiException denial) {
        return jdbc.sql("""
                                INSERT INTO intent_decision (tenant_id, book_id, caller, type,
                                    idempotency_key, payload_hash, outcome, http_status, code, message)
                                VALUES (:tenant, :book, :caller, :type, :key, :hash, :outcome,
                                    CAST(:status AS int), :code, :message)
                                ON CONFLICT DO NOTHING""")
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("caller", caller)
                        .param("type", type.name())
                        .param("key", key)
                        .param("hash", hash)
                        .param("outcome", denial == null ? "ACCEPTED" : "DENIED")
                        .param("status", denial == null ? null : denial.status().value())
                        .param("code", denial == null ? null : denial.code())
                        .param("message", denial == null ? null : denial.getMessage())
                        .update()
                == 1;
    }
}
