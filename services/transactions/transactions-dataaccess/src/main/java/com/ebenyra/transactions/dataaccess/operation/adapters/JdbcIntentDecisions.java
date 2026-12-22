package com.ebenyra.transactions.dataaccess.operation.adapters;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.operation.entities.IntentDecisionRow;
import com.ebenyra.transactions.dataaccess.operation.entities.IntentDenialRow;
import com.ebenyra.transactions.dataaccess.operation.mappers.IntentDecisionRowMapper;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.IntentDenial;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IntentDecisions;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The verdicts of idempotency keys. A refusal is stored with the HTTP status of its kind. */
@Repository
public class JdbcIntentDecisions implements IntentDecisions {

    private final JdbcClient jdbc;

    public JdbcIntentDecisions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<IntentDenial> findDenial(Scope scope, String caller, OperationType type, String key) {
        return jdbc.sql("""
                        SELECT payload_hash, http_status, code, message FROM intent_decision
                        WHERE tenant_id = :tenant AND book_id = :book AND caller = :caller
                            AND type = :type AND idempotency_key = :key AND outcome = 'DENIED'""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .param("type", type.name())
                .param("key", key)
                .query((row, n) -> IntentDecisionRowMapper.toDomain(new IntentDenialRow(
                        row.getString("payload_hash"),
                        row.getInt("http_status"),
                        row.getString("code"),
                        row.getString("message"))))
                .optional();
    }

    @Override
    public boolean accept(MoneyOperation operation) {
        return insert(
                operation.scope(),
                operation.caller(),
                operation.type(),
                operation.idempotencyKey(),
                operation.payloadHash(),
                null);
    }

    @Override
    public boolean deny(Scope scope, String caller, OperationType type, String key, String hash, Problem denial) {
        return insert(scope, caller, type, key, hash, denial);
    }

    private boolean insert(Scope scope, String caller, OperationType type, String key, String hash, Problem denial) {
        IntentDecisionRow row = IntentDecisionRowMapper.toRow(scope, caller, type, key, hash, denial);
        return jdbc.sql("""
                                INSERT INTO intent_decision (tenant_id, book_id, caller, type,
                                    idempotency_key, payload_hash, outcome, http_status, code, message)
                                VALUES (:tenant, :book, :caller, :type, :key, :hash, :outcome,
                                    CAST(:status AS int), :code, :message)
                                ON CONFLICT DO NOTHING""")
                        .param("tenant", row.tenantId())
                        .param("book", row.bookId())
                        .param("caller", row.caller())
                        .param("type", row.type())
                        .param("key", row.idempotencyKey())
                        .param("hash", row.payloadHash())
                        .param("outcome", row.outcome())
                        .param("status", row.httpStatus())
                        .param("code", row.code())
                        .param("message", row.message())
                        .update()
                == 1;
    }
}
