package com.ebenyra.tenancypolicy.application.port;

import java.util.UUID;

/** Whether a change of operator would put an incompatible pair of permissions on a person (S02). */
public interface OperatorChangeEffects {

    enum Effect {
        PERMITTED,
        INCOMPATIBLE,
        UNKNOWN
    }

    record Answer(Effect effect, long sentAtNanos) {}

    /** Called outside any transaction. */
    Answer ask(UUID tenantId, UUID bookId, UUID operatorId);
}
