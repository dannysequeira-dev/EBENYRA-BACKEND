package com.ebenyra.transactions;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.core.Scope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the Transactions database. State changes are conditional, never blind. */
@Repository
public class OperationStore {

    private static final String SELECT = "SELECT * FROM money_operation ";

    private final JdbcClient jdbc;

    public OperationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Reservation(
            UUID id,
            String caller,
            UUID walletId,
            Product product,
            CurrencyUnit currency,
            long amountMinor,
            ReservationState state,
            long version) {}

    public record Expired(Scope scope, Reservation reservation) {}

    public record Counts(long pending, long blocked, long oldestPendingSeconds) {}

    /** Returns false when the idempotency key already exists. */
    public boolean insert(Operation op, String auditReason, Duration lease) {
        return jdbc.sql("""
                                INSERT INTO money_operation (id, tenant_id, book_id, caller, type,
                                    idempotency_key, payload_hash, wallet_id, reservation_id,
                                    original_operation_id, original_journal_id, product, currency,
                                    amount_minor, capture_minor, credit_minor, audit_reason, step,
                                    status, lease_expires_at)
                                VALUES (:id, :tenant, :book, :caller, :type, :key, :hash, :wallet,
                                    CAST(:reservation AS uuid), CAST(:original AS uuid),
                                    CAST(:originalJournal AS uuid), :product, :currency, :amount,
                                    :capture, :credit, :reason, :step, 'PENDING',
                                    now() + make_interval(secs => :leaseMillis / 1000.0))
                                ON CONFLICT (tenant_id, book_id, caller, type, idempotency_key)
                                    DO NOTHING""")
                        .param("id", op.id())
                        .param("tenant", op.scope().tenantId())
                        .param("book", op.scope().bookId())
                        .param("caller", op.caller())
                        .param("type", op.type().name())
                        .param("key", op.idempotencyKey())
                        .param("hash", op.payloadHash())
                        .param("wallet", op.walletId())
                        .param("reservation", op.reservationId())
                        .param("original", op.originalOperationId())
                        .param("originalJournal", op.originalJournalId())
                        .param(
                                "product",
                                op.product() == null ? null : op.product().name())
                        .param("currency", op.currency().code())
                        .param("amount", op.amountMinor())
                        .param("capture", op.captureMinor())
                        .param("credit", op.creditMinor())
                        .param("reason", auditReason)
                        .param("step", op.step().name())
                        .param("leaseMillis", lease.toMillis())
                        .update()
                == 1;
    }

    public Optional<Operation> findByKey(Scope scope, String caller, OperationType type, String key) {
        return jdbc.sql(SELECT + """
                        WHERE tenant_id = :tenant AND book_id = :book AND caller = :caller
                            AND type = :type AND idempotency_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .param("type", type.name())
                .param("key", key)
                .query(OperationStore::map)
                .optional();
    }

    /** Scoped to the owning caller: another integration sees nothing. */
    public Optional<Operation> findOwned(Scope scope, String caller, UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id AND tenant_id = :tenant AND book_id = :book AND caller = :caller")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .query(OperationStore::map)
                .optional();
    }

    public Operation require(UUID id) {
        return jdbc.sql(SELECT + "WHERE id = :id")
                .param("id", id)
                .query(OperationStore::map)
                .single();
    }

    /** Leases one due operation. The new epoch fences out every earlier holder. */
    public Optional<Operation> claim(Duration lease) {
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
                .query(OperationStore::map)
                .optional();
    }

    /** Records progress only if this caller still holds the lease at the expected step. */
    public boolean advance(Operation op, Step next, UUID journalId, Duration lease) {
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

    public boolean reject(Operation op, String reason) {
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

    public boolean block(Operation op, String reason) {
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

    public void defer(Operation op, String reason, Duration delay) {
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

    public void receipt(Operation op, String reference) {
        jdbc.sql("""
                        INSERT INTO step_receipt (operation_id, step, reference, lease_epoch)
                        VALUES (:id, :step, :reference, :epoch)""")
                .param("id", op.id())
                .param("step", op.step().name())
                .param("reference", reference)
                .param("epoch", op.leaseEpoch())
                .update();
    }

    public void createReservation(Scope scope, Reservation reservation, Duration timeToLive) {
        jdbc.sql("""
                        INSERT INTO reservation (reservation_id, tenant_id, book_id, caller,
                            wallet_id, product, currency, amount_minor, state, expires_at)
                        VALUES (:id, :tenant, :book, :caller, :wallet, :product, :currency,
                            :amount, :state,
                            now() + make_interval(secs => CAST(:ttlMillis AS bigint) / 1000.0))""")
                .param("id", reservation.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", reservation.caller())
                .param("wallet", reservation.walletId())
                .param("product", reservation.product().name())
                .param("currency", reservation.currency().code())
                .param("amount", reservation.amountMinor())
                .param("state", reservation.state().name())
                .param("ttlMillis", timeToLive == null ? null : timeToLive.toMillis())
                .update();
    }

    public Optional<Reservation> findReservation(Scope scope, String caller, UUID id) {
        return jdbc.sql("""
                        SELECT * FROM reservation WHERE reservation_id = :id AND tenant_id = :tenant
                            AND book_id = :book AND caller = :caller""")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("caller", caller)
                .query(OperationStore::reservation)
                .optional();
    }

    /** Confirmed, undecided reservations whose own time-to-live has passed. */
    public List<Expired> expiredReservations(Product product, int limit) {
        return jdbc.sql("""
                        SELECT * FROM reservation WHERE state = 'RESERVED' AND product = :product
                            AND expires_at <= now()
                        ORDER BY expires_at, reservation_id LIMIT :limit""")
                .param("product", product.name())
                .param("limit", limit)
                .query((row, n) -> new Expired(
                        new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                        reservation(row, n)))
                .list();
    }

    private static Reservation reservation(ResultSet row, int rowNumber) throws SQLException {
        return new Reservation(
                row.getObject("reservation_id", UUID.class),
                row.getString("caller"),
                row.getObject("wallet_id", UUID.class),
                Product.valueOf(row.getString("product")),
                CurrencyUnit.of(row.getString("currency")),
                row.getLong("amount_minor"),
                ReservationState.valueOf(row.getString("state")),
                row.getLong("version"));
    }

    /** The conditional transition that arbitrates competing decisions. */
    public boolean moveReservation(UUID id, ReservationState from, ReservationState to) {
        return jdbc.sql("""
                                UPDATE reservation SET state = :to, version = version + 1
                                WHERE reservation_id = :id AND state = :from""")
                        .param("to", to.name())
                        .param("id", id)
                        .param("from", from.name())
                        .update()
                == 1;
    }

    public List<UUID> pendingOperationIds(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT id FROM money_operation WHERE tenant_id = :tenant AND book_id = :book
                            AND wallet_id = :wallet AND status = 'PENDING'""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .query(UUID.class)
                .list();
    }

    public Counts counts() {
        return jdbc.sql("""
                        SELECT count(*) AS pending, count(*) FILTER (WHERE recovery_blocked) AS blocked,
                            coalesce(extract(epoch FROM now() - min(created_at)), 0)::bigint AS oldest
                        FROM money_operation WHERE status = 'PENDING'""")
                .query((row, n) -> new Counts(row.getLong("pending"), row.getLong("blocked"), row.getLong("oldest")))
                .single();
    }

    private static Operation map(ResultSet row, int rowNumber) throws SQLException {
        String product = row.getString("product");
        return new Operation(
                row.getObject("id", UUID.class),
                new Scope(row.getObject("tenant_id", UUID.class), row.getObject("book_id", UUID.class)),
                row.getString("caller"),
                OperationType.valueOf(row.getString("type")),
                row.getString("idempotency_key"),
                row.getString("payload_hash"),
                row.getObject("wallet_id", UUID.class),
                row.getObject("reservation_id", UUID.class),
                row.getObject("original_operation_id", UUID.class),
                row.getObject("original_journal_id", UUID.class),
                product == null ? null : Product.valueOf(product),
                CurrencyUnit.of(row.getString("currency")),
                row.getLong("amount_minor"),
                row.getLong("capture_minor"),
                row.getLong("credit_minor"),
                row.getObject("journal_id", UUID.class),
                Step.valueOf(row.getString("step")),
                OperationStatus.valueOf(row.getString("status")),
                row.getString("status_reason"),
                row.getBoolean("recovery_blocked"),
                row.getInt("attempts"),
                row.getLong("lease_epoch"));
    }
}
