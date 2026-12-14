package com.ebenyra.transactions.domain.service.ports.output;

import java.util.UUID;

/** Hands evidence of a recovery to the recovery control plane with the credential of this service. */
public interface RecoveryControlEvidence {

    /** What the control plane answered. Nothing here is an approval. */
    record Receipt(boolean kept, String detail) {}

    /** A refusal or an outage is a receipt, not an exception. */
    Receipt submit(UUID incidentId, byte[] statement);
}
