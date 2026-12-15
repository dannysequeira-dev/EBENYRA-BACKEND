package com.ebenyra.transactions.domain.service.dto.response;

import java.time.Instant;
import java.util.UUID;

/** An operation without a final outcome, as shown to operations staff. */
public record UnfinishedOperationView(
        UUID operationId,
        OperationTypeView type,
        StepView step,
        boolean recoveryBlocked,
        String lastReason,
        int attempts,
        UUID walletId,
        Instant createdAt,
        UUID pendingResumeRequestId) {}
