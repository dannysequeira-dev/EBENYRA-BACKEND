package com.ebenyra.wallet.adapter.out.persistence;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.WalletRepository;
import com.ebenyra.wallet.domain.Balance;
import com.ebenyra.wallet.domain.BalanceChange;
import com.ebenyra.wallet.domain.Hold;
import com.ebenyra.wallet.domain.HoldEnd;
import com.ebenyra.wallet.domain.HoldState;
import com.ebenyra.wallet.domain.Movement;
import com.ebenyra.wallet.domain.Reason;
import com.ebenyra.wallet.domain.ReleaseApproval;
import com.ebenyra.wallet.domain.ReleaseRequest;
import com.ebenyra.wallet.domain.StatusChange;
import com.ebenyra.wallet.domain.Wallet;
import com.ebenyra.wallet.domain.WalletIdentity;
import com.ebenyra.wallet.domain.WalletStatus;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL, so that locks and write sets stay explicit (ADR-013). */
@Repository
public class JdbcWalletRepository implements WalletRepository {

    private static final String SELECT = """
            SELECT id, player_ref, currency, available_minor, held_minor, status, frozen_reason,
                freeze_sequence, version
            FROM wallet_account WHERE id = :id AND tenant_id = :tenant AND book_id = :book""";

    private final JdbcClient jdbc;

    public JdbcWalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UUID openIfAbsent(Scope scope, UUID playerRef, CurrencyUnit currency) {
        jdbc.sql("""
                        INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency)
                        VALUES (:id, :tenant, :book, :player, :currency)
                        ON CONFLICT DO NOTHING""")
                .param("id", WalletIdentity.of(scope, playerRef, currency))
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("player", playerRef)
                .param("currency", currency.code())
                .update();
        return jdbc.sql("""
                        SELECT id FROM wallet_account WHERE tenant_id = :tenant AND book_id = :book
                            AND player_ref = :player AND currency = :currency""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("player", playerRef)
                .param("currency", currency.code())
                .query(UUID.class)
                .single();
    }

    @Override
    public Optional<Wallet> find(Scope scope, UUID walletId) {
        return select(SELECT, scope, walletId);
    }

    @Override
    public Optional<Wallet> lock(Scope scope, UUID walletId) {
        // A blocked FOR UPDATE returns the latest committed row, so a concurrent freeze is seen.
        return select(SELECT + " FOR UPDATE", scope, walletId);
    }

    private Optional<Wallet> select(String sql, Scope scope, UUID walletId) {
        return jdbc.sql(sql)
                .param("id", walletId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> {
                    CurrencyUnit currency = CurrencyUnit.of(row.getString("currency"));
                    return Wallet.stored(
                            row.getObject("id", UUID.class),
                            row.getObject("player_ref", UUID.class),
                            new Balance(
                                    Money.ofMinor(currency, row.getLong("available_minor")),
                                    Money.ofMinor(currency, row.getLong("held_minor"))),
                            WalletStatus.valueOf(row.getString("status")),
                            row.getString("frozen_reason"),
                            row.getLong("freeze_sequence"),
                            row.getLong("version"));
                })
                .optional();
    }

    @Override
    public Optional<Hold> findHold(Scope scope, Wallet wallet, UUID holdId) {
        return jdbc.sql("""
                        SELECT h.amount_minor, h.state, d.operation_id AS decided_by FROM fund_hold h
                        LEFT JOIN hold_decision d ON d.hold_id = h.hold_id
                        WHERE h.hold_id = :hold AND h.wallet_id = :wallet
                            AND h.tenant_id = :tenant AND h.book_id = :book""")
                .param("hold", holdId)
                .param("wallet", wallet.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Hold(
                        holdId,
                        wallet.id(),
                        Money.ofMinor(wallet.currency(), row.getLong("amount_minor")),
                        HoldState.valueOf(row.getString("state")),
                        row.getObject("decided_by", UUID.class)))
                .optional();
    }

    @Override
    public boolean save(Scope scope, BalanceChange change) {
        Wallet after = change.after();
        // The hold goes first: if its identifier is taken, nothing else has been written.
        if (change.opened().isPresent()
                && !addHold(scope, after.id(), change.opened().orElseThrow(), change.operationId())) {
            return false;
        }
        // The database ends a hold only for the operation that decided it.
        change.ended().ifPresent(end -> {
            decide(scope, end.holdId(), end.operationId());
            endHold(end);
        });
        saveBalance(scope, after);
        change.movements().forEach(movement -> addMovement(scope, after, movement));
        return true;
    }

    @Override
    public void decide(Scope scope, UUID holdId, UUID operationId) {
        jdbc.sql("""
                        INSERT INTO hold_decision (hold_id, tenant_id, book_id, operation_id)
                        SELECT :hold, :tenant, :book, :operation
                        WHERE NOT EXISTS (SELECT 1 FROM hold_decision WHERE hold_id = :hold)""")
                .param("hold", holdId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("operation", operationId)
                .update();
    }

    @Override
    public void save(StatusChange change) {
        // The approval is recorded first: the database refuses an unfreeze without it.
        change.approval().ifPresent(this::approve);
        Wallet after = change.after();
        requireOneRow(jdbc.sql("""
                        UPDATE wallet_account SET status = :status, frozen_reason = :reason,
                            freeze_sequence = :sequence, version = :version
                        WHERE id = :id AND version = :version - 1""")
                .param("status", after.status().name())
                .param("reason", after.frozenReason())
                .param("sequence", after.freezeSequence())
                .param("version", after.version())
                .param("id", after.id())
                .update());
    }

    private static void requireOneRow(int updated) {
        if (updated != 1) {
            // A decision taken on a state that was not locked, or that no longer holds.
            throw new IllegalStateException("The wallet is not in the state the decision started from");
        }
    }

    private boolean addHold(Scope scope, UUID walletId, Hold hold, UUID operationId) {
        return jdbc.sql("""
                                INSERT INTO fund_hold (hold_id, tenant_id, book_id, wallet_id,
                                    amount_minor, state, opened_operation_id)
                                VALUES (:hold, :tenant, :book, :wallet, :amount, :state, :operation)
                                ON CONFLICT (hold_id) DO NOTHING""")
                        .param("hold", hold.id())
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("wallet", walletId)
                        .param("amount", hold.amount().minorUnits())
                        .param("state", hold.state().name())
                        .param("operation", operationId)
                        .update()
                == 1;
    }

    private void endHold(HoldEnd end) {
        requireOneRow(jdbc.sql("""
                        UPDATE fund_hold SET state = :state, captured_minor = :captured,
                            released_minor = :released, terminal_operation_id = :operation
                        WHERE hold_id = :hold AND state = 'ACTIVE'""")
                .param("state", end.state().name())
                .param("captured", end.captured().minorUnits())
                .param("released", end.released().minorUnits())
                .param("operation", end.operationId())
                .param("hold", end.holdId())
                .update());
    }

    private void saveBalance(Scope scope, Wallet after) {
        requireOneRow(jdbc.sql("""
                        UPDATE wallet_account SET available_minor = :available, held_minor = :held,
                            version = :version
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book
                            AND version = :version - 1""")
                .param("available", after.balance().available().minorUnits())
                .param("held", after.balance().held().minorUnits())
                .param("version", after.version())
                .param("id", after.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .update());
    }

    private void addMovement(Scope scope, Wallet after, Movement movement) {
        jdbc.sql("""
                        INSERT INTO wallet_movement (id, tenant_id, book_id, wallet_id, kind,
                            amount_minor, hold_id, operation_id, journal_id, available_after, held_after)
                        VALUES (:id, :tenant, :book, :wallet, :kind, :amount, :hold, :operation,
                            :journal, :available, :held)""")
                .param("id", movement.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", after.id())
                .param("kind", movement.kind().name())
                .param("amount", movement.amount().minorUnits())
                .param("hold", movement.holdId())
                .param("operation", movement.operationId())
                .param("journal", movement.journalId())
                .param("available", after.balance().available().minorUnits())
                .param("held", after.balance().held().minorUnits())
                .update();
    }

    @Override
    public boolean addReleaseRequest(Scope scope, UUID walletId, ReleaseRequest request, Reason reason) {
        return jdbc.sql("""
                                INSERT INTO unfreeze_request (id, tenant_id, book_id, wallet_id,
                                    freeze_sequence, requested_by, reason)
                                VALUES (:id, :tenant, :book, :wallet, :sequence, :by, :reason)
                                ON CONFLICT (wallet_id, freeze_sequence) DO NOTHING""")
                        .param("id", request.id())
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("wallet", walletId)
                        .param("sequence", request.freezeSequence())
                        .param("by", request.requestedBy())
                        .param("reason", reason.text())
                        .update()
                == 1;
    }

    @Override
    public Optional<ReleaseRequest> findPendingRelease(UUID requestId, UUID walletId, long freezeSequence) {
        return jdbc.sql("""
                        SELECT requested_by FROM unfreeze_request WHERE id = :id AND wallet_id = :wallet
                            AND freeze_sequence = :sequence AND approved_by IS NULL""")
                .param("id", requestId)
                .param("wallet", walletId)
                .param("sequence", freezeSequence)
                .query((row, n) -> new ReleaseRequest(requestId, freezeSequence, row.getString("requested_by")))
                .optional();
    }

    private void approve(ReleaseApproval approval) {
        requireOneRow(jdbc.sql("""
                        UPDATE unfreeze_request SET approved_by = :by, approved_at = now()
                        WHERE id = :id AND approved_by IS NULL""")
                .param("by", approval.approvedBy())
                .param("id", approval.requestId())
                .update());
    }
}
