package com.ebenyra.transactions.domain;

import java.util.List;
import java.util.UUID;

/**
 * What Transactions has recorded about one operation, for the recovery evidence of Reconciliation:
 * its identity, the fingerprint of its intent, how far its saga got and the references of the steps
 * that completed.
 *
 * @param payloadHash the fingerprint of the intent that the owners store
 * @param journalId the Ledger journal that the saga recorded, absent before the journal step
 * @param completedSteps the steps that have a receipt, in the order they were recorded
 */
public record RecordedOperation(
        UUID operationId,
        OperationType type,
        OperationStatus status,
        Step step,
        boolean blocked,
        UUID reservationId,
        String payloadHash,
        UUID journalId,
        List<String> completedSteps) {

    public RecordedOperation {
        completedSteps = List.copyOf(completedSteps);
    }
}
