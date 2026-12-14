package com.ebenyra.transactions.domain.service.ports.input.service;

/** Cancels reservations past their configured time-to-live. */
public interface ReservationExpiryService {

    /**
     * Cancels what is due. A cancellation is new work of this service, so while it is fenced the
     * worker waits: one admission as regular work at the start decides, and it does nothing else.
     */
    void expireDue();
}
