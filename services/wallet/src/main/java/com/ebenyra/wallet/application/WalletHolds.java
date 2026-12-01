package com.ebenyra.wallet.application;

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

    public record Hold(UUID holdId, String amount, String state) {}
}
