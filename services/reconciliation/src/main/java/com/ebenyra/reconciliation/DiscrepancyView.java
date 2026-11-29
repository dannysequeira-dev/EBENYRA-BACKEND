package com.ebenyra.reconciliation;

import java.time.Instant;
import java.util.UUID;

public record DiscrepancyView(
        UUID discrepancyId,
        UUID runId,
        UUID walletId,
        Evaluator.Kind kind,
        UUID journalId,
        String detail,
        boolean walletFrozen,
        Instant detectedAt) {}
