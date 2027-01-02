package com.ebenyra.playeraccount.application.port;

import java.util.List;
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

    /** Called outside any transaction, in the scope of one book; authorized only with every permission. */
    Answer ask(String requester, List<String> permissions, UUID tenantId, UUID bookId);
}
