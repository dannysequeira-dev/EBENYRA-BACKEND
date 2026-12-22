package com.ebenyra.transactions.domain.core.valueobjects;

import java.time.Instant;
import java.util.UUID;

/** An operation without a final outcome, as shown to operations staff. */
public record UnfinishedOperation(
        UUID operationId,
        OperationType type,
        Step step,
        boolean recoveryBlocked,
        String lastReason,
        int attempts,
        UUID walletId,
        Instant createdAt,
        UUID pendingResumeRequestId) {}
