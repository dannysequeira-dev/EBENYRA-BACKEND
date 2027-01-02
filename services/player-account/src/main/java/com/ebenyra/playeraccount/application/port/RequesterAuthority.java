package com.ebenyra.playeraccount.application.port;

import java.util.UUID;

/** Whether the author of a change may still request it (standing authority of S02). */
public interface RequesterAuthority {

    enum Decision {
        AUTHORIZED,
        DENIED,
        UNKNOWN
    }

    /** @param sentAtNanos the monotonic time at which the question was sent */
    record Answer(Decision decision, long sentAtNanos, UUID decisionId) {}

    /** Called outside any transaction, in the scope of one book. */
    Answer ask(String requester, String permission, UUID tenantId, UUID bookId);
}
