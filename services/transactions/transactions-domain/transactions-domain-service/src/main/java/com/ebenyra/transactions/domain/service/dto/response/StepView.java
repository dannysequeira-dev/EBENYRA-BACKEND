package com.ebenyra.transactions.domain.service.dto.response;

/** The step of a saga as the callers see it: one idempotent remote effect, or {@code DONE}. */
public enum StepView {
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
