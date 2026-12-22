package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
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

    /**
     * Refuses a lift unless the original intent resolved this quarantine: the one operation that may complete its
     * subject has succeeded with exactly the recorded intent, in the scope of the lift, and for a reservation it is
     * the decision about that reservation and the reservation is terminal. This reads the quarantine and what it names;
     * it never changes {@link #requireAllows}, so a lift can never let a competing decision through.
     */
    public void requireResolvedBy(
            java.util.Optional<MoneyOperation> operation, java.util.Optional<Reservation> stake, Scope scope) {
        if (category == Category.LEGACY) {
            throw refused("The intent of a legacy record cannot be verified, so its quarantine is not lifted");
        }
        MoneyOperation completed = operation.orElseThrow(() -> refused("The expected operation does not exist"));
        if (!completed.id().equals(expectedOperation)
                || completed.status() != OperationStatus.SUCCEEDED
                || completed.step() != Step.DONE) {
            throw refused("The expected operation has not succeeded");
        }
        if (!intentHash.equals(completed.payloadHash())) {
            throw refused("The operation did not complete by the recorded intent");
        }
        if (!completed.scope().equals(scope)) {
            throw refused("The operation is not in the scope of the lift");
        }
        if (category == Category.OPERATION) {
            if (!completed.id().equals(subject)) {
                throw refused("The quarantined operation is not the one that succeeded");
            }
            return;
        }
        boolean decision = completed.type().name().startsWith("FINALIZE") || completed.type() == OperationType.CANCEL;
        if (!decision || !subject.equals(completed.reservationId())) {
            throw refused("The operation is not the decision about the quarantined reservation");
        }
        ReservationState state =
                stake.map(Reservation::state).orElseThrow(() -> refused("The quarantined reservation does not exist"));
        if (state != ReservationState.SETTLED_WIN
                && state != ReservationState.SETTLED_LOSS
                && state != ReservationState.SETTLED_PAYOUT
                && state != ReservationState.VOIDED) {
            throw refused("The quarantined reservation is not terminal");
        }
    }

    private static Problem refused(String why) {
        return Problem.conflict("LIFT_REFUSED", why);
    }
}
