package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/**
 * The stored receipt document of a Wallet command. Receipts already written are read back into this
 * record, so its component names, order and status names are a persisted compatibility surface,
 * independent of the response sent to a caller.
 */
public record ReceiptDocument(
        Status status,
        String reason,
        UUID walletId,
        UUID movementId,
        String available,
        String held,
        String currency,
        long walletVersion) {

    public enum Status {
        APPLIED,
        DENIED
    }
}
