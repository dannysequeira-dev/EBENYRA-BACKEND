package com.ebenyra.transactions.domain.service.dto.command;

/** The decisions on a reservation, each named as the operation type that carries it out. */
public enum DecisionType {
    FINALIZE_WIN,
    FINALIZE_LOSS,
    FINALIZE_PAYOUT,
    CANCEL
}
