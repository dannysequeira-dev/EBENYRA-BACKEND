package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.UUID;

/** What an owner answered, read only, about the original command key of one step of an operation. */
public sealed interface OwnerAnswer {

    /** The owner recorded this very operation and intent, and the effect is applied (or the journal exists). */
    record Confirmed(String reference, UUID journalId) implements OwnerAnswer {}

    /** The owner recorded this very operation and intent, and denied it. */
    record Denied(String reason) implements OwnerAnswer {}

    /** The owner holds the key for another operation or another intent, or reports a conflict of identity. */
    record Mismatch() implements OwnerAnswer {}

    /** The owner holds a receipt that predates receipt identities, and never guesses one. */
    record Unrecorded() implements OwnerAnswer {}

    /** The owner holds nothing under the key. */
    record NotFound() implements OwnerAnswer {}

    /** No answer: unreachable, timed out, a server error or a body that cannot be read. */
    record Unavailable(String reason) implements OwnerAnswer {}

    /** A stable text of the answer, which the digest of the evidence is computed over. */
    default String fingerprint() {
        return switch (this) {
            case Confirmed confirmed -> "CONFIRMED:" + confirmed.reference() + ":" + confirmed.journalId();
            case Denied denied -> "DENIED:" + denied.reason();
            case Mismatch ignored -> "MISMATCH";
            case Unrecorded ignored -> "UNRECORDED";
            case NotFound ignored -> "NOT_FOUND";
            case Unavailable unavailable -> "UNAVAILABLE:" + unavailable.reason();
        };
    }
}
