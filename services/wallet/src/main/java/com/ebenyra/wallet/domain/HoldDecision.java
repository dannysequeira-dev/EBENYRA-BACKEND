package com.ebenyra.wallet.domain;

/** Whether a hold was placed. */
public sealed interface HoldDecision {

    record Placed(BalanceChange change) implements HoldDecision {}

    record Denied(Denial reason) implements HoldDecision {}
}
