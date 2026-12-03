package com.ebenyra.transactions.domain;

import com.ebenyra.platform.core.Problem;
import java.util.UUID;

/**
 * An operation or a reservation that a recovery found lost or ambiguous. Only the intent that was
 * recorded for it may complete it: nothing is recreated, released, reversed or compensated for it.
 *
 * @param subject the operation or the reservation that is under recovery
 * @param expectedOperation the one operation that may complete it
 * @param intentHash the fingerprint of the one intent that may complete it
 */
public record Quarantine(
        String findingId,
        UUID incidentId,
        long epoch,
        Category category,
        UUID subject,
        UUID expectedOperation,
        String intentHash) {

    public enum Category {
        /** An effect that an owner holds and Transactions does not know. */
        OPERATION,
        /** A reservation whose hold, decision or settlement is lost or contradicted. */
        RESERVATION,
        /** A record older than derived identities, whose intent cannot be verified. */
        LEGACY
    }

    /**
     * Refuses a new operation that would complete the subject with anything else than the recorded
     * intent: another intent under the same identity, or another decision about the same stake.
     */
    public void requireAllows(MoneyOperation operation) {
        if (category == Category.RESERVATION) {
            boolean decision =
                    operation.type().name().startsWith("FINALIZE") || operation.type() == OperationType.CANCEL;
            if (decision && subject.equals(operation.reservationId()) && !expectedOperation.equals(operation.id())) {
                throw Problem.conflict(
                        "RESERVATION_UNDER_RECOVERY", "Only the recorded decision may complete this reservation");
            }
        } else if (subject.equals(operation.id()) && !intentHash.equals(operation.payloadHash())) {
            throw Problem.conflict(
                    "IDEMPOTENCY_CONFLICT", "The key was used with another payload than the recovered one");
        }
    }
}
