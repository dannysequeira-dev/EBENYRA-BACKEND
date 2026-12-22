package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.Discrepancy;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.Orphan;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The runs and their evidence. Evidence is only ever added; it is marked once its wallet is frozen. */
public interface ReconciliationRuns {

    void start(UUID runId, Scope scope, String requestedBy);

    void finish(UUID runId, RunStatus status, RunTotals totals);

    /** @return the identifier of the new discrepancy */
    UUID recordFinding(UUID runId, Scope scope, UUID walletId, Evaluator.Finding finding);

    UUID recordOrphan(UUID runId, Scope scope, Orphan orphan);

    void markFrozen(UUID runId, UUID walletId);

    /**
     * Starts a run that reads for a recovery: the epoch, incident and checkpoint are part of it. Only one such run
     * of an incident and a scope can be running; another is refused with {@code RECOVERY_RUN_IN_PROGRESS}.
     */
    void startRecovery(UUID runId, Scope scope, String requestedBy, UUID incidentId, long epoch, long checkpoint);

    /**
     * Ends a recovery run with the ticket that it held and the digest of its evidence; a run that got no ticket has
     * sequence 0 and no digest.
     */
    void finishRecovery(
            UUID runId, RunStatus status, RunTotals totals, int findings, long runSequence, String evidenceDigest);

    /** The highest freeze sequence that the Wallet was seen to confirm; 0 when none. */
    long recordedFreezeSequence(Scope scope, UUID walletId);

    /** Remembers a confirmed freeze. A lower sequence than the one known changes nothing. */
    void recordFreeze(Scope scope, UUID walletId, UUID runId, long freezeSequence, boolean baseline);

    Optional<ReconciliationRun> find(Scope scope, UUID runId);

    List<Discrepancy> discrepancies(Scope scope, int limit);

    long discrepantWallets();
}
