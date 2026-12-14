package com.ebenyra.transactions.domain.service.dto.command;

import java.util.UUID;

/** One finding of a reconciliation run, with the one intent that may complete its subject. */
public record QuarantineFinding(
        String findingId, Category category, UUID subject, UUID expectedOperation, String intentHash) {

    /** The categories of a quarantine as a caller states them, with the names of the domain in the same order. */
    public enum Category {
        OPERATION,
        RESERVATION,
        LEGACY
    }
}
