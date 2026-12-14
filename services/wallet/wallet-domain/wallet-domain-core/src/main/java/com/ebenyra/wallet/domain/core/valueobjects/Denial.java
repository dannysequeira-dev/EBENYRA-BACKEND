package com.ebenyra.wallet.domain.core.valueobjects;

/**
 * A refusal of a hold that is an outcome, not a failure: it is recorded in the command receipt and
 * replayed. The names are persisted.
 */
public enum Denial {
    WALLET_BLOCKED,
    INSUFFICIENT_FUNDS,
    /** A binding only: the hold has ended, or another operation decides it. */
    HOLD_DECIDED
}
