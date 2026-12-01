package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.KeptApproval;
import java.util.List;
import java.util.UUID;

/**
 * Submitted approvals. One is never rewritten: it is pending until it is consumed by a reopening or
 * voided, and its nonce can never be used again.
 */
public interface Approvals {

    /** Every pending approval, of any incident. */
    List<KeptApproval> pending();

    List<KeptApproval> consumed(UUID incident);

    boolean nonceUsed(String nonce);

    void keep(KeptApproval approval, long logSequence);

    void markConsumed(UUID approvalId);

    void markVoid(UUID approvalId, String reason);
}
