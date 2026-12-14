package com.ebenyra.transactions.dataaccess.operation.entities;

import java.util.UUID;

/** A {@code money_operation} row. */
public record MoneyOperationRow(
        UUID id,
        UUID tenantId,
        UUID bookId,
        String caller,
        String type,
        String idempotencyKey,
        String payloadHash,
        UUID walletId,
        UUID reservationId,
        UUID originalOperationId,
        UUID originalJournalId,
        String product,
        String currency,
        long amountMinor,
        long captureMinor,
        long creditMinor,
        UUID journalId,
        String step,
        String status,
        String statusReason,
        boolean recoveryBlocked,
        int attempts,
        long leaseEpoch) {}
