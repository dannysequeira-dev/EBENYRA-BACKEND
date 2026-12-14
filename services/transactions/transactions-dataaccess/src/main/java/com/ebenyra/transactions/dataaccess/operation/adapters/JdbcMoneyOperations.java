package com.ebenyra.transactions.dataaccess.operation.adapters;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.operation.entities.MoneyOperationRow;
import com.ebenyra.transactions.dataaccess.operation.mappers.OperationRowMapper;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.valueobjects.Backlog;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.PendingOperation;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedOperation;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The saga SQL of the Transactions database. State changes are conditional, never blind. */
@Repository
public class JdbcMoneyOperations implements MoneyOperations {

    private static final String SELECT = "SELECT * FROM money_operation ";

    private final JdbcClient jdbc;

    public JdbcMoneyOperations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(MoneyOperation op, String auditReason, Duration lease) {
        MoneyOperationRow row = OperationRowMapper.toRow(op);
        return jdbc.sql("""
                                INSERT INTO money_operation (id, tenant_id, book_id, caller, type,
                                    idempotency_key, payload_hash, wallet_id, reservation_id,
                                    original_operation_id, original_journal_id, product, currency,
                                    amount_minor, capture_minor, credit_minor, audit_reason, step,
                                    status, lease_expires_at, identity_version)
                                VALUES (:id, :tenant, :book, :caller, :type, :key, :hash, :wallet,
                                    CAST(:reservation AS uuid), CAST(:original AS uuid),
                                    CAST(:originalJournal AS uuid), :product, :currency, :amount,
                                    :capture, :credit, :reason, :step, 'PENDING',
                                    now() + make_interval(secs => :leaseMillis / 1000.0), 1)
                                ON CONFLICT (tenant_id, book_id, caller, type, idempotency_key)
                                    DO NOTHING""")
                        .param("id", row.id())
                        .param("tenant", row.tenantId())
                        .param("book", row.bookId())
                        .param("caller", row.caller())
                        .param("type", row.type())
                        .param("key", row.idempotencyKey())
                        .param("hash", row.payloadHash())
                        .param("wallet", row.walletId())
                        .param("reservation", row.reservationId())
                        .param("original", row.originalOperationId())
                        .param("originalJournal", row.originalJournalId())
                        .param("product", row.product())
                        .param("currency", row.currency())
                        .param("amount", row.amountMinor())
                        .param("capture", row.captureMinor())
                        .param("credit", row.creditMinor())
                        .param("reason", auditReason)
                        .param("step", row.step())
                        .param("leaseMillis", lease.toMillis())
                        .update()
                == 1;
    }

    @Override
    public Optional<MoneyOperation> findByKey(Scope scope, String caller, OperationType type, String key) {
        return jdbc.sql(SELECT + """
                        WHERE tenant_id = :tenant AND book_id = :book AND caller = :caller
                            AND type = :type AND idempotency_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .param("type", type.name())
                .param("key", key)
                .query(JdbcMoneyOperations::map)
                .optional();
    }

    @Override
    public Optional<MoneyOperation> findOwned(Scope scope, String caller, UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id AND tenant_id = :tenant AND book_id = :book AND caller = :caller")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .query(JdbcMoneyOperations::map)
                .optional();
    }

    @Override
    public Optional<MoneyOperation> find(UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id")
                .param("id", id)
                .query(JdbcMoneyOperations::map)
                .optional();
    }

    @Override
    public MoneyOperation require(UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id")
                .param("id", id)
                .query(JdbcMoneyOperations::map)
                .single();
    }

    @Override
    public Optional<MoneyOperation> claim(Duration lease) {
        return jdbc.sql("""
                        UPDATE money_operation SET lease_epoch = lease_epoch + 1,
                            lease_expires_at = now() + make_interval(secs => :leaseMillis / 1000.0),
                            updated_at = now()
                        WHERE id = (
                            SELECT id FROM money_operation
                            WHERE status = 'PENDING' AND NOT recovery_blocked
                                AND next_attempt_at <= now() AND lease_expires_at <= now()
                            ORDER BY next_attempt_at
                            LIMIT 1 FOR UPDATE SKIP LOCKED)
                        RETURNING *""")
                .param("leaseMillis", lease.toMillis())
                .query(JdbcMoneyOperations::map)
                .optional();
    }

    @Override
    public boolean advance(MoneyOperation op, Step next, UUID journalId, Duration lease) {
        OperationStatus status = next == Step.DONE ? OperationStatus.SUCCEEDED : OperationStatus.PENDING;
        return jdbc.sql("""
                                UPDATE money_operation SET step = :next, status = :status,
                                    journal_id = coalesce(CAST(:journal AS uuid), journal_id),
                                    attempts = 0, next_attempt_at = now(),
                                    lease_expires_at = now() + make_interval(secs => :leaseMillis / 1000.0),
                                    updated_at = now()
                                WHERE id = :id AND lease_epoch = :epoch AND step = :current
                                    AND status = 'PENDING' AND NOT recovery_blocked""")
                        .param("next", next.name())
                        .param("status", status.name())
                        .param("journal", journalId)
                        .param("leaseMillis", lease.toMillis())
                        .param("id", op.id())
                        .param("epoch", op.leaseEpoch())
                        .param("current", op.step().name())
                        .update()
                == 1;
    }

    @Override
    public boolean reject(MoneyOperation op, String reason) {
        return jdbc.sql("""
                                UPDATE money_operation SET status = 'REJECTED', status_reason = :reason,
                                    updated_at = now()
                                WHERE id = :id AND lease_epoch = :epoch AND step = :current
                                    AND status = 'PENDING'""")
                        .param("reason", reason)
                        .param("id", op.id())
                        .param("epoch", op.leaseEpoch())
                        .param("current", op.step().name())
                        .update()
                == 1;
    }

    @Override
    public boolean block(MoneyOperation op, String reason) {
        return jdbc.sql("""
                                UPDATE money_operation SET recovery_blocked = true,
                                    status_reason = :reason, lease_expires_at = now(), updated_at = now()
                                WHERE id = :id AND lease_epoch = :epoch AND step = :current
                                    AND status = 'PENDING'""")
                        .param("reason", reason)
                        .param("id", op.id())
                        .param("epoch", op.leaseEpoch())
                        .param("current", op.step().name())
                        .update()
                == 1;
    }

    @Override
    public void defer(MoneyOperation op, String reason, Duration delay) {
        jdbc.sql("""
                        UPDATE money_operation SET attempts = attempts + 1, status_reason = :reason,
                            next_attempt_at = now() + make_interval(secs => :delayMillis / 1000.0),
                            lease_expires_at = now(), updated_at = now()
                        WHERE id = :id AND lease_epoch = :epoch AND step = :current
                            AND status = 'PENDING'""")
                .param("reason", reason)
                .param("delayMillis", delay.toMillis())
                .param("id", op.id())
                .param("epoch", op.leaseEpoch())
                .param("current", op.step().name())
                .update();
    }

    @Override
    public void receipt(MoneyOperation op, String reference) {
        jdbc.sql("""
                        INSERT INTO step_receipt (operation_id, step, reference, lease_epoch)
                        VALUES (:id, :step, :reference, :epoch)""")
                .param("id", op.id())
                .param("step", op.step().name())
                .param("reference", reference)
                .param("epoch", op.leaseEpoch())
                .update();
    }

    @Override
    public List<PendingOperation> pendingOperations(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT id, recovery_blocked FROM money_operation
                        WHERE tenant_id = :tenant AND book_id = :book
                            AND wallet_id = :wallet AND status = 'PENDING'""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .query((row, n) ->
                        new PendingOperation(row.getObject("id", UUID.class), row.getBoolean("recovery_blocked")))
                .list();
    }

    @Override
    public List<RecordedOperation> recordedOperations(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT o.id, o.type, o.status, o.step, o.recovery_blocked, o.reservation_id,
                            o.payload_hash, o.journal_id, o.identity_version,
                            coalesce((SELECT array_agg(r.step ORDER BY r.recorded_at, r.step)
                                      FROM step_receipt r WHERE r.operation_id = o.id), '{}') AS steps
                        FROM money_operation o
                        WHERE o.tenant_id = :tenant AND o.book_id = :book AND o.wallet_id = :wallet
                        ORDER BY o.id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .query((row, n) -> new RecordedOperation(
                        row.getObject("id", UUID.class),
                        OperationType.valueOf(row.getString("type")),
                        OperationStatus.valueOf(row.getString("status")),
                        Step.valueOf(row.getString("step")),
                        row.getBoolean("recovery_blocked"),
                        row.getObject("reservation_id", UUID.class),
                        row.getString("payload_hash"),
                        row.getObject("journal_id", UUID.class),
                        (Integer) row.getObject("identity_version"),
                        List.of((String[]) row.getArray("steps").getArray())))
                .list();
    }

    @Override
    public List<UUID> walletsWithOperations(Scope scope, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT DISTINCT o.wallet_id FROM money_operation o
                        WHERE o.tenant_id = :tenant AND o.book_id = :book
                            AND (CAST(:after AS uuid) IS NULL OR o.wallet_id > CAST(:after AS uuid))
                            AND (o.status <> 'REJECTED'
                                OR EXISTS (SELECT 1 FROM step_receipt r WHERE r.operation_id = o.id))
                        ORDER BY o.wallet_id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", after)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    @Override
    public List<UUID> reversalIds(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT id FROM money_operation WHERE tenant_id = :tenant AND book_id = :book
                            AND wallet_id = :wallet AND type = 'REVERSE' ORDER BY id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .query(UUID.class)
                .list();
    }

    @Override
    public Backlog backlog() {
        return jdbc.sql("""
                        SELECT count(*) AS pending, count(*) FILTER (WHERE recovery_blocked) AS blocked,
                            coalesce(extract(epoch FROM now() - min(created_at)), 0)::bigint AS oldest
                        FROM money_operation WHERE status = 'PENDING'""")
                .query((row, n) -> new Backlog(row.getLong("pending"), row.getLong("blocked"), row.getLong("oldest")))
                .single();
    }

    private static final String OBSERVED = """
            WHERE id = :id AND status = 'PENDING' AND step = :current AND attempts = :attempts
                AND NOT recovery_blocked""";

    @Override
    public List<OperationUnderResolution> unfinished(Scope scope) {
        return jdbc.sql("""
                        SELECT o.*, o.identity_version IS NULL AS legacy,
                            EXISTS (SELECT 1 FROM recovery_quarantine q
                                    WHERE (q.category IN ('OPERATION', 'LEGACY') AND q.subject = o.id)
                                        OR (q.category = 'RESERVATION' AND q.subject = o.reservation_id))
                                AS quarantined
                        FROM money_operation o
                        WHERE o.status = 'PENDING'
                            AND (CAST(:tenant AS uuid) IS NULL OR o.tenant_id = CAST(:tenant AS uuid))
                            AND (CAST(:book AS uuid) IS NULL OR o.book_id = CAST(:book AS uuid))
                        ORDER BY o.id""")
                .param("tenant", scope == null ? null : scope.tenantId())
                .param("book", scope == null ? null : scope.bookId())
                .query((row, n) -> new OperationUnderResolution(
                        map(row, n), row.getBoolean("legacy"), row.getBoolean("quarantined")))
                .list();
    }

    @Override
    public long countUnfinished(Scope scope) {
        return jdbc.sql("""
                        SELECT count(*) FROM money_operation
                        WHERE status = 'PENDING'
                            AND (CAST(:tenant AS uuid) IS NULL OR tenant_id = CAST(:tenant AS uuid))
                            AND (CAST(:book AS uuid) IS NULL OR book_id = CAST(:book AS uuid))""")
                .param("tenant", scope == null ? null : scope.tenantId())
                .param("book", scope == null ? null : scope.bookId())
                .query(Long.class)
                .single();
    }

    @Override
    public boolean resolveHold(MoneyOperation observed) {
        // A lock, so that a saga that is about to record cannot change the operation under the recovery's record.
        return jdbc.sql("SELECT id FROM money_operation " + OBSERVED + " FOR UPDATE")
                .param("id", observed.id())
                .param("current", observed.step().name())
                .param("attempts", observed.attempts())
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    @Override
    public boolean resolveAdvance(MoneyOperation observed, Step next, UUID journalId) {
        OperationStatus status = next == Step.DONE ? OperationStatus.SUCCEEDED : OperationStatus.PENDING;
        return jdbc.sql("""
                                UPDATE money_operation SET step = :next, status = :status,
                                    journal_id = coalesce(CAST(:journal AS uuid), journal_id),
                                    attempts = 0, next_attempt_at = now(), lease_epoch = lease_epoch + 1,
                                    lease_expires_at = now(), updated_at = now()
                                """ + OBSERVED)
                        .param("next", next.name())
                        .param("status", status.name())
                        .param("journal", journalId)
                        .param("id", observed.id())
                        .param("current", observed.step().name())
                        .param("attempts", observed.attempts())
                        .update()
                == 1;
    }

    @Override
    public boolean resolveReject(MoneyOperation observed, String reason) {
        return jdbc.sql("""
                                UPDATE money_operation SET status = 'REJECTED', status_reason = :reason,
                                    lease_epoch = lease_epoch + 1, updated_at = now()
                                """ + OBSERVED)
                        .param("reason", reason)
                        .param("id", observed.id())
                        .param("current", observed.step().name())
                        .param("attempts", observed.attempts())
                        .update()
                == 1;
    }

    @Override
    public void resolveReceipt(UUID operationId, Step step, String reference) {
        jdbc.sql("""
                        INSERT INTO step_receipt (operation_id, step, reference, lease_epoch)
                        SELECT id, :step, :reference, lease_epoch FROM money_operation WHERE id = :id
                        ON CONFLICT DO NOTHING""")
                .param("id", operationId)
                .param("step", step.name())
                .param("reference", reference)
                .update();
    }

    private static MoneyOperation map(ResultSet row, int rowNumber) throws SQLException {
        return OperationRowMapper.toDomain(new MoneyOperationRow(
                row.getObject("id", UUID.class),
                row.getObject("tenant_id", UUID.class),
                row.getObject("book_id", UUID.class),
                row.getString("caller"),
                row.getString("type"),
                row.getString("idempotency_key"),
                row.getString("payload_hash"),
                row.getObject("wallet_id", UUID.class),
                row.getObject("reservation_id", UUID.class),
                row.getObject("original_operation_id", UUID.class),
                row.getObject("original_journal_id", UUID.class),
                row.getString("product"),
                row.getString("currency"),
                row.getLong("amount_minor"),
                row.getLong("capture_minor"),
                row.getLong("credit_minor"),
                row.getObject("journal_id", UUID.class),
                row.getString("step"),
                row.getString("status"),
                row.getString("status_reason"),
                row.getBoolean("recovery_blocked"),
                row.getInt("attempts"),
                row.getLong("lease_epoch")));
    }
}
