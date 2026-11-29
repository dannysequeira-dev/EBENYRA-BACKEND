package com.ebenyra.wallet;

import java.util.UUID;

/** The recorded receipt of a Wallet command. {@code DENIED} means no balance changed. */
public record CommandResult(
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
