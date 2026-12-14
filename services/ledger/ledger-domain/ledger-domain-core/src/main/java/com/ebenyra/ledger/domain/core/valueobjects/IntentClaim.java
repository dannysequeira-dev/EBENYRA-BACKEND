package com.ebenyra.ledger.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * What the caller says a journal is for (ADR-019): the fingerprint of the original intent and, for a
 * settlement, the reservation it settles. The Ledger keeps both with the journal, so it can refuse a
 * second meaning of an operation or a second settlement without trusting the caller's database.
 */
public record IntentClaim(String intentHash, UUID reservationId) {

    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");

    public void requireWellFormed() {
        if (intentHash == null || !FINGERPRINT.matcher(intentHash).matches()) {
            throw Problem.invalid("INVALID_REQUEST", "A well-formed intent fingerprint is required");
        }
    }

    /** @param recorded the stored fingerprint; absent for a journal older than fingerprints */
    public void requireSameIntent(String recorded) {
        if (recorded != null && !recorded.equals(intentHash)) {
            throw Problem.conflict("OPERATION_CONFLICT", "The operation was journaled for another intent");
        }
    }
}
