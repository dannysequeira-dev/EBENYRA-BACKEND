package com.ebenyra.wallet;

import java.util.List;
import java.util.UUID;

/** One consistent snapshot of a wallet and its permanent movements, for reconciliation. */
public record WalletAudit(
        UUID walletId,
        String currency,
        String available,
        String held,
        long version,
        String status,
        List<Movement> movements) {

    public WalletAudit {
        movements = List.copyOf(movements);
    }

    /** A {@code CAPTURE} or {@code CREDIT}; each must be explained by a Ledger journal. */
    public record Movement(String kind, String amount, UUID operationId, UUID journalId) {}
}
