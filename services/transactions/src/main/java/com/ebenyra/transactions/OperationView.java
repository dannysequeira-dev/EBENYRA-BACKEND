package com.ebenyra.transactions;

import java.util.UUID;

/** Authoritative status of an intent. Only {@code SUCCEEDED} means the money moved. */
public record OperationView(
        UUID operationId,
        OperationType type,
        OperationStatus status,
        String reason,
        boolean recoveryBlocked,
        UUID walletId,
        UUID reservationId,
        ReservationState reservationState,
        String amount,
        String currency,
        UUID journalId) {}
