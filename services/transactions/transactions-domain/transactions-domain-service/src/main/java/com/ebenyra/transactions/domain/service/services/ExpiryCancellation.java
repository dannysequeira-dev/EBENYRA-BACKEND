package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Reservation;

/** The cancellation that only the expiry use case asks for. No caller outside the domain service reaches it. */
public interface ExpiryCancellation {

    /**
     * Cancels an expired reservation on behalf of its owner. It competes at the commit decision
     * point like any other decision.
     */
    void expire(Scope scope, Reservation reservation);
}
