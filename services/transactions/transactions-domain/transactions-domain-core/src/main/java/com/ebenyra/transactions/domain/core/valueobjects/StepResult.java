package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.UUID;

/** What is known after attempting a step. */
public sealed interface StepResult {

    /** The effect is durably applied. */
    record Applied(UUID journalId, String reference) implements StepResult {}

    /** The owner refused and nothing changed on its side. */
    record Refused(String reason) implements StepResult {}

    /** Retrying cannot help; a human must resolve it. */
    record Blocked(String reason) implements StepResult {}

    /** The outcome is unknown or temporary; replay the same command later. */
    record Unknown(String reason) implements StepResult {}
}
