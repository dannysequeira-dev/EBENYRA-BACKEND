package com.ebenyra.marketpublication.application.port;

import com.ebenyra.marketpublication.domain.Delivery;

/** The inbox of this service, inside the transaction of the effect. */
public interface Deliveries {

    enum Verdict {
        APPLY,
        DUPLICATE,
        /** The fact contradicts an accepted one, or its aggregate is quarantined already. */
        CONFLICT
    }

    Verdict receive(Delivery delivery);
}
