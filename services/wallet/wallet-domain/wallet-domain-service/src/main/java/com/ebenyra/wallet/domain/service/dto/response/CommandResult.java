package com.ebenyra.wallet.domain.service.dto.response;

import java.util.UUID;

/**
 * The response of a Wallet command. {@code DENIED} means no balance changed. Its shape is part of the
 * HTTP contract.
 */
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
