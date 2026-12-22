package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import java.util.UUID;

/** Records a fact in the transaction of the state change it describes. */
public interface ReconciliationEvents {

    void runFinished(Scope scope, UUID runId, RunStatus status, RunTotals totals);

    /** @param walletId absent for an orphan that matches no wallet */
    void discrepancyOpened(Scope scope, UUID discrepancyId, UUID walletId, Evaluator.Kind kind);
}
