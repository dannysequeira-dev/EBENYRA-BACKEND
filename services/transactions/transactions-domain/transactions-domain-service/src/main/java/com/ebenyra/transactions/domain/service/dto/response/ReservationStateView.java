package com.ebenyra.transactions.domain.service.dto.response;

/** The state of a reservation as the callers see it. The names are those of the reservation states of the domain. */
public enum ReservationStateView {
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
