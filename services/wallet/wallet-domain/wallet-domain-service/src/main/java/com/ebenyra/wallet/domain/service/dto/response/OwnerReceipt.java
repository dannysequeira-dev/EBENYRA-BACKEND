package com.ebenyra.wallet.domain.service.dto.response;

import java.util.UUID;

/**
 * What this Wallet holds under a command key, for a caller that names the operation and the intent it
 * expects (ADR-024). The receipt is the one that was recorded, unchanged, and it is shown only when
 * the key was recorded for that operation and that intent: {@code MISMATCH} and {@code UNRECORDED}
 * carry no receipt, because a receipt of another command proves nothing about this one.
 */
public record OwnerReceipt(
        String commandKey, Identity identity, UUID operationId, String intentHash, CommandResult receipt) {

    public enum Identity {
        /** The key was recorded for the named operation and the named intent. */
        MATCH,
        /** The key was recorded for another operation or another intent. */
        MISMATCH,
        /** The receipt predates receipt identities, so its operation cannot be stated. */
        UNRECORDED
    }
}
