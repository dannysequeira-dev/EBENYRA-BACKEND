package com.ebenyra.transactions.domain;

public enum ReservationState {
    RESERVE_PENDING,
    RESERVED,
    RESERVE_REJECTED,
    FINALIZE_PENDING,
    SETTLED_WIN,
    SETTLED_LOSS,
    SETTLED_PAYOUT,
    RELEASE_PENDING,
    VOIDED,
    REVERSAL_PENDING,
    REVERSED
}
