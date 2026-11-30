package com.ebenyra.reconciliation.application.port;

import com.ebenyra.platform.core.Scope;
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

    Optional<ReconciliationRun> find(Scope scope, UUID runId);

    List<Discrepancy> discrepancies(Scope scope, int limit);

    long discrepantWallets();
}
