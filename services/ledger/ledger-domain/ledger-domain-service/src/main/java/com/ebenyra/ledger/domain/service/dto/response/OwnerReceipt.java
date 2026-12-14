package com.ebenyra.ledger.domain.service.dto.response;

import java.util.UUID;

/**
 * What this Ledger holds under a posting key, for a caller that names the operation and the intent it
 * expects (ADR-024). The journal is the receipt of a posting, shown as the posting answered. It is shown
 * only when the key was recorded for that operation and that intent: {@code MISMATCH} and
 * {@code UNRECORDED} carry no journal, because a journal of another command proves nothing about this one.
 */
public record OwnerReceipt(
        String postingKey, Identity identity, UUID operationId, String intentHash, JournalView journal) {

    public enum Identity {
        /** The key was recorded for the named operation and the named intent. */
        MATCH,
        /** The key was recorded for another operation or another intent. */
        MISMATCH,
        /** The journal predates intent fingerprints, so its intent cannot be stated. */
        UNRECORDED
    }
}
