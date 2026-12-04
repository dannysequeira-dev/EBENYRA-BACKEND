package com.ebenyra.transactions.application.port;

import com.ebenyra.platform.core.Scope;
import com.ebenyra.transactions.domain.Backlog;
import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.OperationType;
import com.ebenyra.transactions.domain.PendingOperation;
import com.ebenyra.transactions.domain.RecordedOperation;
import com.ebenyra.transactions.domain.Step;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The persisted sagas. Every state change is conditional on the lease that the caller holds. */
public interface MoneyOperations {

    /** Persists a new operation under a lease. False when the idempotency key already exists. */
    boolean insert(MoneyOperation operation, String auditReason, Duration lease);

    Optional<MoneyOperation> findByKey(Scope scope, String caller, OperationType type, String key);

    /** Scoped to the owning caller: another integration sees nothing. */
    Optional<MoneyOperation> findOwned(Scope scope, String caller, UUID id);

    MoneyOperation require(UUID id);

    /** Leases one due operation. The new epoch fences out every earlier holder. */
    Optional<MoneyOperation> claim(Duration lease);

    /** Records progress only if this caller still holds the lease at the expected step. */
    boolean advance(MoneyOperation operation, Step next, UUID journalId, Duration lease);

    boolean reject(MoneyOperation operation, String reason);

    boolean block(MoneyOperation operation, String reason);

    void defer(MoneyOperation operation, String reason, Duration delay);

    void receipt(MoneyOperation operation, String reference);

    List<PendingOperation> pendingOperations(Scope scope, UUID walletId);

    /** Every operation of a wallet with its recorded steps, in identifier order. */
    List<RecordedOperation> recordedOperations(Scope scope, UUID walletId);

    /**
     * The wallets that have at least one operation that reached an owner (a step receipt) or that was not rejected,
     * by identifier, after the one given. An operation rejected before any owner saw it, for a wallet that may never
     * have existed, says nothing about any owner and is no wallet to examine. A recovery
     * run needs them so that a wallet that another owner forgot is still examined.
     */
    List<UUID> walletsWithOperations(Scope scope, UUID after, int limit);

    /** The reversals of a wallet, whatever their outcome. */
    List<UUID> reversalIds(Scope scope, UUID walletId);

    Backlog backlog();
}
