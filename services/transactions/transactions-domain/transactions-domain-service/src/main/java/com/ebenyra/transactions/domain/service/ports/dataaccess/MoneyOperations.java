package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.valueobjects.Backlog;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.PendingOperation;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedOperation;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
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

    /** An operation by its identity alone, for a check that no caller owns. */
    Optional<MoneyOperation> find(UUID id);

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

    /**
     * Every operation that has no final outcome, whether or not it is blocked, by identifier, with what the recovery
     * needs to know of it. The caller reads it in one snapshot.
     *
     * @param scope the one scope, or null for every scope of the deployment
     */
    List<OperationUnderResolution> unfinished(Scope scope);

    /** How many operations have no final outcome. */
    long countUnfinished(Scope scope);

    /**
     * Whether the operation is still exactly as the recovery read it: pending, at the same step, with the same
     * attempts, and not blocked. The write of a recovery that finds nothing to change is conditional on it, as every
     * other write of a resolution is.
     */
    boolean resolveHold(MoneyOperation observed);

    /**
     * Moves a pending operation to its next step only if it is still as observed (compare-and-set on status, step and
     * attempts), and takes its lease epoch beyond the one of any saga that was already running, so that a late record
     * of that saga loses.
     */
    boolean resolveAdvance(MoneyOperation observed, Step next, UUID journalId);

    /** Rejects a pending operation under the same compare-and-set. */
    boolean resolveReject(MoneyOperation observed, String reason);

    /** Records the receipt of a step that an owner confirmed. A receipt that exists is kept. */
    void resolveReceipt(UUID operationId, Step step, String reference);
}
