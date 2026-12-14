package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.List;

/**
 * The conclusion about one unfinished operation: the steps that the owners confirm, in order, and why the walk
 * stopped where it did.
 *
 * @param classification the class of the stop; {@code CONFIRMED} when every remaining step is confirmed
 * @param before the step at which the operation was examined
 * @param confirmed the steps that the evidence confirms, in the order of the saga
 * @param after where the confirmed steps lead, {@code DONE} for a finished operation
 * @param stop the step whose evidence ended the walk, absent when the operation is finished or was not read
 * @param reason the owner's reason or the failure that was seen, for the record
 * @param evidence the answers that the conclusion rests on, one per line, which the digest is computed over
 */
public record UnfinishedResolution(
        UnfinishedClassification classification,
        Step before,
        List<ConfirmedStep> confirmed,
        Step after,
        Step stop,
        String reason,
        String evidence) {

    public UnfinishedResolution {
        confirmed = List.copyOf(confirmed);
    }

    /** Whether the owners confirm every remaining step. */
    public boolean finishes() {
        return classification == UnfinishedClassification.CONFIRMED;
    }

    public boolean rejects() {
        return classification == UnfinishedClassification.DEFINITIVE_REFUSAL;
    }

    /** The step an escalation is about: where the walk stopped, or else where the operation was. */
    public Step subject() {
        return stop != null ? stop : before;
    }
}
