package com.ebenyra.transactions.domain.core.valueobjects;

/** One idempotent remote effect of a saga, or {@code DONE}. */
public enum Step {
    WALLET_VERIFY,
    WALLET_HOLD,
    WALLET_BIND,
    LEDGER_POST,
    LEDGER_REVERSE,
    WALLET_CAPTURE,
    WALLET_CREDIT,
    WALLET_RELEASE,
    DONE
}
