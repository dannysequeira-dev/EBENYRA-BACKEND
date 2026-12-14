package com.ebenyra.wallet.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * A snapshot of a wallet and one page of its permanent movements, for reconciliation. Pages belong
 * to the same instant only if they report the same {@code version}. {@code nextAfter} is absent on
 * the last page.
 */
public record WalletAudit(
        UUID walletId,
        String currency,
        String available,
        String held,
        long version,
        String status,
        List<Movement> movements,
        UUID nextAfter) {

    public WalletAudit {
        movements = List.copyOf(movements);
    }

    /** A {@code CAPTURE} or {@code CREDIT}; each must be explained by a Ledger journal. */
    public record Movement(String kind, String amount, UUID operationId, UUID journalId) {}
}
