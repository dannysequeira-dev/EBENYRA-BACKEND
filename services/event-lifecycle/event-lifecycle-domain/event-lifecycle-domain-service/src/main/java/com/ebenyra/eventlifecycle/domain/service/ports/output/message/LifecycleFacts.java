package com.ebenyra.eventlifecycle.domain.service.ports.output.message;

import com.ebenyra.eventlifecycle.domain.service.dto.message.LifecycleFact;

/** The outbox of the service, written in the transaction of the change. */
public interface LifecycleFacts {

    void record(LifecycleFact fact);
}
