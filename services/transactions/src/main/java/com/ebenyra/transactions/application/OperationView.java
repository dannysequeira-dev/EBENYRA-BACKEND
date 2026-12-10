package com.ebenyra.transactions.application;

import com.ebenyra.transactions.domain.OperationStatus;
import com.ebenyra.transactions.domain.OperationType;
import com.ebenyra.transactions.domain.ReservationState;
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
