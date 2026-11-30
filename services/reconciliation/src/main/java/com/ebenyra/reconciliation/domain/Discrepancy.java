package com.ebenyra.reconciliation.domain;

import java.time.Instant;
import java.util.UUID;

/** {@code walletId} is absent for orphan Ledger lines that match no wallet. */
public record Discrepancy(
        UUID discrepancyId,
        UUID runId,
        UUID walletId,
        Evaluator.Kind kind,
        UUID journalId,
        String detail,
        boolean walletFrozen,
        Instant detectedAt,
        String accountRef,
        String currency) {}
