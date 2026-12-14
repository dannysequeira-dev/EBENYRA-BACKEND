package com.ebenyra.wallet.domain.service.dto.response;

import java.util.UUID;

/**
 * The recorded receipt of a Wallet command. {@code DENIED} means no balance changed. It is also the
 * stored receipt document and the response body, so its shape is a compatibility surface.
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
