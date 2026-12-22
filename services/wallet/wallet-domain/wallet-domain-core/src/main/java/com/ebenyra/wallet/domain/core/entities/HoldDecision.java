package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.wallet.domain.core.valueobjects.Denial;

/** Whether a hold was placed. */
public sealed interface HoldDecision {

    record Placed(BalanceChange change) implements HoldDecision {}

    record Denied(Denial reason) implements HoldDecision {}
}
