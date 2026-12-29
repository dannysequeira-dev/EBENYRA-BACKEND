package com.ebenyra.experiencequery.application.port;

import com.ebenyra.experiencequery.domain.Delivery;

/** The inbox of the facts this projection is built from. Joins the transaction of the effect. */
public interface Deliveries {

    enum Verdict {
        APPLY,
        DUPLICATE,
        CONFLICT
    }

    /** Each generation of the view has its own record of what it received. */
    Verdict receive(Delivery delivery, long generation);
}
