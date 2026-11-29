package com.ebenyra.reconciliation;

import java.time.Instant;
import java.util.UUID;

/** Only {@code PASSED} states that every wallet checked agreed with the Ledger. */
public record RunView(
        UUID runId,
        Status status,
        int walletsChecked,
        int consistent,
        int inFlight,
        int inconclusive,
        int discrepant,
        int orphanAccounts,
        Instant startedAt,
        Instant finishedAt) {

    public enum Status {
        RUNNING,
        PASSED,
        DISCREPANCIES,
        INCONCLUSIVE,
        FAILED
    }
}
