package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.UUID;

/**
 * A step that the evidence confirms. {@code journalId} is the journal that the Ledger holds, for a Ledger step.
 */
public record ConfirmedStep(Step step, String reference, UUID journalId) {}
