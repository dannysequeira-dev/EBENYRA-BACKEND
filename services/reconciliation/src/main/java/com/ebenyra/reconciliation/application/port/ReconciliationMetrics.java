package com.ebenyra.reconciliation.application.port;

import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.RunStatus;

/** The outcomes that operations staff watch. */
public interface ReconciliationMetrics {

    void runFinished(RunStatus status);

    void discrepancyRecorded(Evaluator.Kind kind);
}
