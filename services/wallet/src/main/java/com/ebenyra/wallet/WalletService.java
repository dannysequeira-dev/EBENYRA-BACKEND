package com.ebenyra.wallet;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.CommandReceipts;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.core.RequestHash;
import com.ebenyra.platform.core.Scope;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies idempotent spendability effects. Every command locks exactly one wallet row, which
 * serializes concurrent spending per wallet. There is deliberately no command that debits without a
 * hold, and none that sets a balance.
 */
@Service
public class WalletService {

    private final JdbcClient jdbc;
    private final CommandReceipts receipts;
    private final Outbox outbox;

    public WalletService(JdbcClient jdbc, CommandReceipts receipts, Outbox outbox) {
        this.jdbc = jdbc;
        this.receipts = receipts;
        this.outbox = outbox;
    }

    private record Account(UUID id, UUID playerRef, CurrencyUnit currency, Money available, Money held, long version) {}

    private record Hold(Money amount, String state) {}

    /** The balance effect of one command, applied together with its movement rows. */
    private record Change(Money available, Money held) {}

    @Transactional
    public WalletView open(Scope scope, UUID playerRef, CurrencyUnit currency) {
        jdbc.sql("""
                        INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency)
                        VALUES (:id, :tenant, :book, :player, :currency)
                        ON CONFLICT (tenant_id, book_id, player_ref, currency) DO NOTHING""")
                .param("id", UUID.randomUUID())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("player", playerRef)
                .param("currency", currency.code())
                .update();
        UUID id = jdbc.sql("""
                        SELECT id FROM wallet_account WHERE tenant_id = :tenant AND book_id = :book
                            AND player_ref = :player AND currency = :currency""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("player", playerRef)
                .param("currency", currency.code())
                .query(UUID.class)
                .single();
        return view(load(scope, id, false));
    }

    @Transactional(readOnly = true)
    public WalletView get(Scope scope, UUID walletId) {
        return view(load(scope, walletId, false));
    }

    @Transactional
    public CommandResult hold(
            Scope scope, UUID walletId, String commandKey, UUID operationId, UUID holdId, Money amount) {
        requirePositive(amount);
        String hash = RequestHash.of(
                "hold", walletId, operationId, holdId, amount.currency().code(), amount.minorUnits());
        return execute(scope, commandKey, hash, () -> {
            Account account = lock(scope, walletId, amount.currency());
            if (isFrozen(walletId)) {
                return result(CommandResult.Status.DENIED, "WALLET_BLOCKED", account, null);
            }
            if (account.available().compareTo(amount) < 0) {
                return result(CommandResult.Status.DENIED, "INSUFFICIENT_FUNDS", account, null);
            }
            int inserted = jdbc.sql("""
                            INSERT INTO fund_hold (hold_id, tenant_id, book_id, wallet_id,
                                amount_minor, state, opened_operation_id)
                            VALUES (:hold, :tenant, :book, :wallet, :amount, 'ACTIVE', :operation)
                            ON CONFLICT (hold_id) DO NOTHING""")
                    .param("hold", holdId)
                    .param("tenant", scope.tenantId())
                    .param("book", scope.bookId())
                    .param("wallet", walletId)
                    .param("amount", amount.minorUnits())
                    .param("operation", operationId)
                    .update();
            if (inserted == 0) {
                throw ApiException.conflict("HOLD_EXISTS", "The hold identifier is already used");
            }
            Change change =
                    new Change(account.available().minus(amount), account.held().plus(amount));
            Account updated = apply(scope, account, change);
            UUID movement = movement(scope, updated, "HOLD", amount, holdId, operationId, null);
            publish(scope, "FundsReserved", updated, operationId);
            return result(CommandResult.Status.APPLIED, null, updated, movement);
        });
    }

    /**
     * Ends a hold against a confirmed journal: {@code capture} leaves the wallet, {@code release}
     * returns to available, and {@code credit} is added to available.
     */
    @Transactional
    public CommandResult capture(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            Money capture,
            Money release,
            Money credit) {
        requirePositive(capture);
        if (release.isNegative() || credit.isNegative()) {
            throw ApiException.invalid("INVALID_AMOUNT", "Amounts must not be negative");
        }
        String hash = RequestHash.of(
                "capture",
                walletId,
                holdId,
                operationId,
                journalId,
                capture.currency().code(),
                capture.minorUnits(),
                release.minorUnits(),
                credit.minorUnits());
        return execute(scope, commandKey, hash, () -> {
            Account account = lock(scope, walletId, capture.currency());
            Hold hold = activeHold(scope, account, holdId);
            if (!capture.plus(release).equals(hold.amount())) {
                throw ApiException.conflict("HOLD_AMOUNT_MISMATCH", "Capture plus release must equal the hold");
            }
            finishHold(holdId, "CAPTURED", capture, release, operationId);
            Change change = new Change(
                    account.available().plus(release).plus(credit),
                    account.held().minus(hold.amount()));
            Account updated = apply(scope, account, change);
            UUID movement = movement(scope, updated, "CAPTURE", capture, holdId, operationId, journalId);
            if (release.isPositive()) {
                movement(scope, updated, "RELEASE", release, holdId, operationId, null);
            }
            if (credit.isPositive()) {
                movement(scope, updated, "CREDIT", credit, holdId, operationId, journalId);
            }
            publish(scope, "ReservationCaptured", updated, operationId);
            return result(CommandResult.Status.APPLIED, null, updated, movement);
        });
    }

    @Transactional
    public CommandResult release(Scope scope, UUID walletId, UUID holdId, String commandKey, UUID operationId) {
        String hash = RequestHash.of("release", walletId, holdId, operationId);
        return execute(scope, commandKey, hash, () -> {
            Account account = lock(scope, walletId, null);
            Hold hold = activeHold(scope, account, holdId);
            Money zero = Money.zero(account.currency());
            finishHold(holdId, "RELEASED", zero, hold.amount(), operationId);
            Change change = new Change(
                    account.available().plus(hold.amount()), account.held().minus(hold.amount()));
            Account updated = apply(scope, account, change);
            UUID movement = movement(scope, updated, "RELEASE", hold.amount(), holdId, operationId, null);
            publish(scope, "FundsReleased", updated, operationId);
            return result(CommandResult.Status.APPLIED, null, updated, movement);
        });
    }

    /** Adds funds that the Ledger has already journaled. */
    @Transactional
    public CommandResult credit(
            Scope scope, UUID walletId, String commandKey, UUID operationId, UUID journalId, Money amount) {
        requirePositive(amount);
        String hash = RequestHash.of(
                "credit", walletId, operationId, journalId, amount.currency().code(), amount.minorUnits());
        return execute(scope, commandKey, hash, () -> {
            Account account = lock(scope, walletId, amount.currency());
            Change change = new Change(account.available().plus(amount), account.held());
            Account updated = apply(scope, account, change);
            UUID movement = movement(scope, updated, "CREDIT", amount, null, operationId, journalId);
            publish(scope, "WalletBalanceChanged", updated, operationId);
            return result(CommandResult.Status.APPLIED, null, updated, movement);
        });
    }

    /** Called after the wallet row is locked, so a concurrent freeze is already visible. */
    private boolean isFrozen(UUID walletId) {
        return jdbc.sql("SELECT status = 'FROZEN' FROM wallet_account WHERE id = :id")
                .param("id", walletId)
                .query(Boolean.class)
                .single();
    }

    /** Wallet identifiers of a scope in a stable order, for paging. */
    @Transactional(readOnly = true)
    public List<UUID> list(Scope scope, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT id FROM wallet_account WHERE tenant_id = :tenant AND book_id = :book
                            AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
                        ORDER BY id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", after)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    /** Repeatable read, so that the balances and movements describe the same instant. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WalletAudit audit(Scope scope, UUID walletId, UUID after, int limit) {
        Account account = load(scope, walletId, false);
        String status = jdbc.sql("SELECT status FROM wallet_account WHERE id = :id")
                .param("id", walletId)
                .query(String.class)
                .single();
        record Row(UUID id, WalletAudit.Movement movement) {}
        // One row more than asked tells whether another page exists.
        List<Row> rows = jdbc.sql("""
                        SELECT id, kind, amount_minor, operation_id, journal_id FROM wallet_movement
                        WHERE wallet_id = :id AND journal_id IS NOT NULL
                            AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
                        ORDER BY id LIMIT :limit""")
                .param("id", walletId)
                .param("after", after)
                .param("limit", limit + 1)
                .query((row, n) -> new Row(
                        row.getObject("id", UUID.class),
                        new WalletAudit.Movement(
                                row.getString("kind"),
                                Money.ofMinor(account.currency(), row.getLong("amount_minor"))
                                        .toAmountString(),
                                row.getObject("operation_id", UUID.class),
                                row.getObject("journal_id", UUID.class))))
                .list();
        UUID next = rows.size() > limit ? rows.get(limit - 1).id() : null;
        return new WalletAudit(
                walletId,
                account.currency().code(),
                account.available().toAmountString(),
                account.held().toAmountString(),
                account.version(),
                status,
                rows.stream().limit(limit).map(Row::movement).toList(),
                next);
    }

    /**
     * Idempotent in effect: freezing a frozen wallet keeps the first reason. It does advance the
     * freeze sequence, so that a release requested before the new evidence can no longer be approved.
     */
    @Transactional
    public void freeze(Scope scope, UUID walletId, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 200) {
            throw ApiException.invalid("REASON_REQUIRED", "A reason of up to 200 characters is required");
        }
        Account account = lock(scope, walletId, null);
        boolean alreadyFrozen = isFrozen(walletId);
        jdbc.sql("""
                        UPDATE wallet_account SET status = 'FROZEN',
                            frozen_reason = coalesce(frozen_reason, :reason),
                            freeze_sequence = freeze_sequence + 1, version = version + 1
                        WHERE id = :id""").param("reason", reason).param("id", walletId).update();
        outbox.append(
                scope,
                alreadyFrozen ? "WalletFreezeReaffirmed" : "WalletFrozen",
                "Wallet",
                walletId,
                account.version() + 1,
                Map.of("reason", reason));
    }

    private CommandResult execute(Scope scope, String commandKey, String hash, Supplier<CommandResult> effect) {
        return receipts.execute(scope, commandKey, hash, CommandResult.class, effect);
    }

    private static void requirePositive(Money amount) {
        if (!amount.isPositive()) {
            throw ApiException.invalid("INVALID_AMOUNT", "The amount must be positive");
        }
    }

    private Account lock(Scope scope, UUID walletId, CurrencyUnit expected) {
        Account account = load(scope, walletId, true);
        if (expected != null && !account.currency().equals(expected)) {
            throw ApiException.conflict("CURRENCY_MISMATCH", "The wallet holds another currency");
        }
        return account;
    }

    private Account load(Scope scope, UUID walletId, boolean forUpdate) {
        String sql = """
                SELECT id, player_ref, currency, available_minor, held_minor, version
                FROM wallet_account WHERE id = :id AND tenant_id = :tenant AND book_id = :book""";
        return jdbc.sql(forUpdate ? sql + " FOR UPDATE" : sql)
                .param("id", walletId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> {
                    CurrencyUnit currency = CurrencyUnit.of(row.getString("currency"));
                    return new Account(
                            row.getObject("id", UUID.class),
                            row.getObject("player_ref", UUID.class),
                            currency,
                            Money.ofMinor(currency, row.getLong("available_minor")),
                            Money.ofMinor(currency, row.getLong("held_minor")),
                            row.getLong("version"));
                })
                .optional()
                .orElseThrow(ApiException::notFound);
    }

    private Hold activeHold(Scope scope, Account account, UUID holdId) {
        Hold hold = jdbc.sql("""
                        SELECT amount_minor, state FROM fund_hold
                        WHERE hold_id = :hold AND wallet_id = :wallet
                            AND tenant_id = :tenant AND book_id = :book""")
                .param("hold", holdId)
                .param("wallet", account.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Hold(
                        Money.ofMinor(account.currency(), row.getLong("amount_minor")), row.getString("state")))
                .optional()
                .orElseThrow(ApiException::notFound);
        if (!"ACTIVE".equals(hold.state())) {
            throw ApiException.conflict("HOLD_TERMINAL", "The hold already reached a terminal state");
        }
        return hold;
    }

    private void finishHold(UUID holdId, String state, Money captured, Money released, UUID operationId) {
        jdbc.sql("""
                        UPDATE fund_hold SET state = :state, captured_minor = :captured,
                            released_minor = :released, terminal_operation_id = :operation
                        WHERE hold_id = :hold""")
                .param("state", state)
                .param("captured", captured.minorUnits())
                .param("released", released.minorUnits())
                .param("operation", operationId)
                .param("hold", holdId)
                .update();
    }

    private Account apply(Scope scope, Account account, Change change) {
        jdbc.sql("""
                        UPDATE wallet_account SET available_minor = :available, held_minor = :held,
                            version = version + 1
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book""")
                .param("available", change.available().minorUnits())
                .param("held", change.held().minorUnits())
                .param("id", account.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .update();
        return new Account(
                account.id(),
                account.playerRef(),
                account.currency(),
                change.available(),
                change.held(),
                account.version() + 1);
    }

    private UUID movement(
            Scope scope, Account after, String kind, Money amount, UUID holdId, UUID operationId, UUID journalId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO wallet_movement (id, tenant_id, book_id, wallet_id, kind,
                            amount_minor, hold_id, operation_id, journal_id, available_after, held_after)
                        VALUES (:id, :tenant, :book, :wallet, :kind, :amount, :hold, :operation,
                            :journal, :available, :held)""")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", after.id())
                .param("kind", kind)
                .param("amount", amount.minorUnits())
                .param("hold", holdId)
                .param("operation", operationId)
                .param("journal", journalId)
                .param("available", after.available().minorUnits())
                .param("held", after.held().minorUnits())
                .update();
        return id;
    }

    private void publish(Scope scope, String eventType, Account after, UUID operationId) {
        outbox.append(
                scope,
                eventType,
                "Wallet",
                after.id(),
                after.version(),
                Map.of(
                        "operationId",
                        operationId.toString(),
                        "currency",
                        after.currency().code()));
    }

    private static CommandResult result(CommandResult.Status status, String reason, Account account, UUID movement) {
        return new CommandResult(
                status,
                reason,
                account.id(),
                movement,
                account.available().toAmountString(),
                account.held().toAmountString(),
                account.currency().code(),
                account.version());
    }

    private static WalletView view(Account account) {
        return new WalletView(
                account.id(),
                account.playerRef(),
                account.currency().code(),
                account.available().toAmountString(),
                account.held().toAmountString(),
                account.version(),
                Instant.now());
    }
}
