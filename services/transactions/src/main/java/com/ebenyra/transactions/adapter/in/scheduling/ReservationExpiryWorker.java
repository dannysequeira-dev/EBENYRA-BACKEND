package com.ebenyra.transactions.adapter.in.scheduling;

import com.ebenyra.transactions.application.ReservationExpiryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules reservation expiry. Disabling recovery disables it too. */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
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
