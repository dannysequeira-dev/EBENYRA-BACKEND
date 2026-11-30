package com.ebenyra.wallet.application;

import com.ebenyra.wallet.domain.Denial;
import com.ebenyra.wallet.domain.Wallet;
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

    static CommandResult applied(Wallet wallet, UUID movementId) {
        return of(Status.APPLIED, null, wallet, movementId);
    }

    static CommandResult denied(Wallet wallet, Denial reason) {
        return of(Status.DENIED, reason.name(), wallet, null);
    }

    private static CommandResult of(Status status, String reason, Wallet wallet, UUID movementId) {
        return new CommandResult(
                status,
                reason,
                wallet.id(),
                movementId,
                wallet.balance().available().toAmountString(),
                wallet.balance().held().toAmountString(),
                wallet.currency().code(),
                wallet.version());
    }
}
