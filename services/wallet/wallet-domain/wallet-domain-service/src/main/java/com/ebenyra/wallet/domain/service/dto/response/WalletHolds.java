package com.ebenyra.wallet.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Every hold of a wallet as it stood at one version, for reconciliation against the reservations that
 * should own them. Holds are not journaled, so nothing else can show that one is missing.
 */
public record WalletHolds(UUID walletId, long version, List<Hold> holds) {

    public WalletHolds {
        holds = List.copyOf(holds);
    }

    /** @param decidedBy the operation that holds the decision; absent while undecided */
    public record Hold(UUID holdId, String amount, String state, UUID decidedBy) {}
}
