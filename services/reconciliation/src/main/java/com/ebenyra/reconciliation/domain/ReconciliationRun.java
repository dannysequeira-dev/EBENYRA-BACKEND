package com.ebenyra.reconciliation.domain;

import java.time.Instant;
import java.util.UUID;

/** One reconciliation run and what it established. */
public record ReconciliationRun(
        UUID runId,
        RunStatus status,
        int walletsChecked,
        int consistent,
        int inFlight,
        int inconclusive,
        int discrepant,
        int orphanAccounts,
        Instant startedAt,
        Instant finishedAt) {}
