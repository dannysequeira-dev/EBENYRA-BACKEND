package com.ebenyra.transactions.dataaccess.operation.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.operation.entities.ResumeRequestRow;
import com.ebenyra.transactions.dataaccess.operation.mappers.OperationRowMapper;
import com.ebenyra.transactions.domain.core.entities.ResumeRequest;
import com.ebenyra.transactions.domain.core.valueobjects.Blockage;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedOperation;
import com.ebenyra.transactions.domain.service.ports.dataaccess.ResumeRequests;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL of the resolution workflow. */
@Repository
public class JdbcResumeRequests implements ResumeRequests {

    private final JdbcClient jdbc;

    public JdbcResumeRequests(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<UnfinishedOperation> unfinished(Scope scope, int limit) {
        return jdbc.sql("""
                        SELECT o.*, r.id AS request_id FROM money_operation o
                        LEFT JOIN recovery_resume r ON r.operation_id = o.id
                            AND r.lease_epoch = o.lease_epoch AND r.approved_by IS NULL
                            AND o.recovery_blocked
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND o.status = 'PENDING'
                        ORDER BY o.recovery_blocked DESC, o.created_at, o.id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("limit", limit)
                .query((row, n) -> new UnfinishedOperation(
                        row.getObject("id", UUID.class),
                        OperationType.valueOf(row.getString("type")),
                        Step.valueOf(row.getString("step")),
                        row.getBoolean("recovery_blocked"),
                        row.getString("status_reason"),
                        row.getInt("attempts"),
                        row.getObject("wallet_id", UUID.class),
                        row.getTimestamp("created_at").toInstant(),
                        row.getObject("request_id", UUID.class)))
                .list();
    }

    @Override
    public Optional<Blockage> lock(Scope scope, UUID operationId) {
        return jdbc.sql("""
                        SELECT recovery_blocked, lease_epoch FROM money_operation
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book AND status = 'PENDING'
                        FOR UPDATE""")
                .param("id", operationId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Blockage(row.getBoolean("recovery_blocked"), row.getLong("lease_epoch")))
                .optional();
    }

    @Override
    public boolean insertRequest(UUID id, UUID operationId, long epoch, String requestedBy, String reason) {
        return jdbc.sql("""
                                INSERT INTO recovery_resume (id, operation_id, lease_epoch, requested_by, reason)
                                VALUES (:id, :operation, :epoch, :by, :reason)
                                ON CONFLICT (operation_id, lease_epoch) DO NOTHING""")
                        .param("id", id)
                        .param("operation", operationId)
                        .param("epoch", epoch)
                        .param("by", requestedBy)
                        .param("reason", reason)
                        .update()
                == 1;
    }

    @Override
    public Optional<ResumeRequest> pendingRequest(UUID requestId, UUID operationId, long epoch) {
        return jdbc.sql("""
                        SELECT requested_by FROM recovery_resume WHERE id = :id AND operation_id = :operation
                            AND lease_epoch = :epoch AND approved_by IS NULL""")
                .param("id", requestId)
                .param("operation", operationId)
                .param("epoch", epoch)
                .query((row, n) ->
                        OperationRowMapper.toDomain(new ResumeRequestRow(requestId, row.getString("requested_by"))))
                .optional();
    }

    @Override
    public void approve(UUID requestId, String approvedBy) {
        jdbc.sql("UPDATE recovery_resume SET approved_by = :by, approved_at = now() WHERE id = :id")
                .param("by", approvedBy)
                .param("id", requestId)
                .update();
    }

    @Override
    public void unblock(UUID operationId) {
        jdbc.sql("""
                        UPDATE money_operation SET recovery_blocked = false, attempts = 0,
                            lease_epoch = lease_epoch + 1, next_attempt_at = now(),
                            lease_expires_at = now(), updated_at = now()
                        WHERE id = :id""").param("id", operationId).update();
    }
}
