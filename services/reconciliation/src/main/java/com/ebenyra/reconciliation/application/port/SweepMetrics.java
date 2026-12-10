package com.ebenyra.reconciliation.application.port;

import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.time.Duration;

/** What operations staff watch about the schedule. */
public interface SweepMetrics {

    /** A sweep ended with this status after this long, and with this many of its scopes not covered. */
    void sweepFinished(SweepStatus status, Duration took, int uncoveredScopes);

    void scopeFinished(SweepOutcome outcome);

    /** A tick that started nothing: the fence was not open, or another instance held the sweep. */
    void sweepSkipped(String reason);
}
