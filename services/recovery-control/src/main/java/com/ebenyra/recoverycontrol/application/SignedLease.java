package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import java.util.List;

/**
 * A state statement and the signature of the state key.
 *
 * @param statement Base64 of the canonical statement
 * @param reopening what a service needs to verify the opening itself; null unless the state is open
 *     after an authorized reopening
 */
public record SignedLease(String statement, String signature, Reopening reopening) {

    /**
     * The two approvals that opened the epoch and the trust document under which they were made. A
     * service verifies them against the roots of its own configuration, so the state key alone cannot
     * reopen it.
     */
    public record Reopening(SignedTrustDocument trustDocument, List<Approval> approvals) {

        public Reopening {
            approvals = List.copyOf(approvals);
        }
    }

    /** @param statement Base64 of the canonical approval statement */
    public record Approval(String statement, String signature) {}
}
