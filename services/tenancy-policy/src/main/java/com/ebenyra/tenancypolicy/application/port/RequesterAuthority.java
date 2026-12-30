package com.ebenyra.tenancypolicy.application.port;

import java.util.UUID;

/** Whether the author of a change may still request it. S02 answers this from C3 on. */
public interface RequesterAuthority {

    enum Decision {
        AUTHORIZED,
        DENIED,
        UNKNOWN
    }

    /**
     * @param sentAtNanos the monotonic time of the asker at which the question was sent: the age of an answer counts
     *     from there
     */
    record Answer(Decision decision, long sentAtNanos) {}

    /** Called outside any transaction. */
    Answer ask(String requester, String permission, UUID tenantId, UUID bookId);
}
