package com.ebenyra.reconciliation.application.port;

/** Hands the evidence of a recovery run to the recovery control plane. */
public interface RecoveryControlEvidence {

    /** What the control plane answered. Nothing here is an approval. */
    record Receipt(boolean kept, String detail) {}

    /**
     * @param statement the canonical statement of the run
     * @return whether the control plane kept it; a refusal or an outage is a receipt, not an exception
     */
    Receipt submit(java.util.UUID incidentId, byte[] statement);
}
