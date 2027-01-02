package com.ebenyra.tenancypolicy.application.port;

import java.util.UUID;

/** Whether the author of a change may still request it (standing authority of S02). */
public interface RequesterAuthority {

    enum Decision {
        AUTHORIZED,
        DENIED,
        UNKNOWN
    }

    /**
     * @param sentAtNanos the monotonic time of the asker at which the question was sent: the age of an answer counts
     *     from there
     * @param decisionId the decision of S02, null when there was none
     */
    record Answer(Decision decision, long sentAtNanos, UUID decisionId) {}

    /**
     * Called outside any transaction.
     *
     * @param scopeKind PLATFORM, TENANT or BOOK: the namespace of the requester and the scope that is asked about
     */
    Answer ask(String requester, String permission, String scopeKind, UUID tenantId, UUID bookId);
}
