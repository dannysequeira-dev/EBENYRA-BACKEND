package com.ebenyra.transactions.domain.service.dto.response;

import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import java.util.List;
import java.util.UUID;

/**
 * What Transactions has recorded about one operation, for the recovery evidence of Reconciliation:
 * its identity, the fingerprint of its intent, how far its saga got and the references of the steps
 * that completed.
 *
 * @param payloadHash the fingerprint of the intent that the owners store
 * @param journalId the Ledger journal that the saga recorded, absent before the journal step
 * @param identityVersion 1 for an identifier derived from the intent; absent for a record older than that,
 *     whose random identifier is never rewritten
 * @param completedSteps the steps that have a receipt, in the order they were recorded
 */
public record RecordedOperationView(
        UUID operationId,
        OperationType type,
        OperationStatus status,
        Step step,
        boolean blocked,
        UUID reservationId,
        String payloadHash,
        UUID journalId,
        Integer identityVersion,
        List<String> completedSteps) {

    public RecordedOperationView {
        completedSteps = List.copyOf(completedSteps);
    }
}
