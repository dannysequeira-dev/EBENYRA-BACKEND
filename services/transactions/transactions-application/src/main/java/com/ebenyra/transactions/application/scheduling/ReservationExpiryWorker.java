package com.ebenyra.transactions.application.scheduling;

import com.ebenyra.transactions.domain.service.ports.input.service.ReservationExpiryService;
import org.springframework.scheduling.annotation.Scheduled;

/** Schedules reservation expiry. Disabling recovery disables it too. */
public class ReservationExpiryWorker {

    private final ReservationExpiryService service;

    public ReservationExpiryWorker(ReservationExpiryService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery.interval}")
    public void run() {
        service.expireDue();
    }
}
