package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.UUID;

/**
 * A step of an operation that has a receipt, which an owner may have lost in a restore.
 *
 * @param owner {@code wallet} or {@code ledger}
 * @param legacy the operation is older than derived identities and is never sent again
 */
public record RecordedStep(UUID operationId, String owner, Step step, boolean legacy) {

    public String command() {
        return owner + ":" + operationId + ":" + step;
    }
}
