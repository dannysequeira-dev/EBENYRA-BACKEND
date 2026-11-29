package com.ebenyra.transactions;

/** One idempotent remote effect of a saga, or {@code DONE}. */
public enum Step {
    WALLET_VERIFY,
    WALLET_HOLD,
    LEDGER_POST,
    LEDGER_REVERSE,
    WALLET_CAPTURE,
    WALLET_CREDIT,
    WALLET_RELEASE,
    DONE
}
