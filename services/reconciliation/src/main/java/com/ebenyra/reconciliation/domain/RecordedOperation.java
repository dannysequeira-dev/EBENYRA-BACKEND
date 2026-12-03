package com.ebenyra.reconciliation.domain;

import java.util.Set;
import java.util.UUID;

/**
 * What Transactions has recorded about one operation: the fingerprint of its intent, how far its saga
 * got, and the steps that have a receipt.
 */
public record RecordedOperation(
        UUID operationId,
        String type,
        String status,
        boolean blocked,
        UUID reservationId,
        String payloadHash,
        UUID journalId,
        Integer identityVersion,
        Set<String> completedSteps) {

    public RecordedOperation {
        completedSteps = Set.copyOf(completedSteps);
    }

    /** Older than derived identities: its random identifier and its intent cannot be verified. */
    boolean isLegacy() {
        return identityVersion == null;
    }

    boolean isDecision() {
        return type.startsWith("FINALIZE") || type.equals("CANCEL");
    }

    boolean isRejected() {
        return status.equals("REJECTED");
    }
}
