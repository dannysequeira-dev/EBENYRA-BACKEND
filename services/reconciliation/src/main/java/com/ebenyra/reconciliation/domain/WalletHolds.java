package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.Money;
import java.util.List;
import java.util.UUID;

/** The holds of a wallet as it stood at one version. */
public record WalletHolds(long version, List<Held> holds) {

    public WalletHolds {
        holds = List.copyOf(holds);
    }

    /** @param decidedBy absent while no operation holds the decision */
    public record Held(UUID holdId, Money amount, String state, UUID decidedBy) {}
}
