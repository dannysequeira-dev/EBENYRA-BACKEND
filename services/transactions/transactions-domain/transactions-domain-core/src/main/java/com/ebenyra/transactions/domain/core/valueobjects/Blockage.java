package com.ebenyra.transactions.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;

/** Whether a pending operation is blocked, and the lease epoch that identifies the blockage. */
public record Blockage(boolean blocked, long leaseEpoch) {

    public long requireBlocked() {
        if (!blocked) {
            throw Problem.conflict("NOT_BLOCKED", "The operation is not blocked");
        }
        return leaseEpoch;
    }
}
