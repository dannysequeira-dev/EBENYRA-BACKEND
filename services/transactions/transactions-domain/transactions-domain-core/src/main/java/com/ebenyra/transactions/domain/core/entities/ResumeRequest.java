package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;

/** A request to resume a blocked operation. Another principal must approve it. */
public record ResumeRequest(UUID id, String requestedBy) {

    public void requireApprover(String approver) {
        if (requestedBy.equals(approver)) {
            throw new Problem(ErrorKind.FORBIDDEN, "SAME_PRINCIPAL", "The requester cannot approve the request", false);
        }
    }
}
