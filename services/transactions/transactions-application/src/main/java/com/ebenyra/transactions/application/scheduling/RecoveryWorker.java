package com.ebenyra.transactions.application.scheduling;

import com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService;
import org.springframework.scheduling.annotation.Scheduled;

/** Schedules the recovery of operations whose lease expired. */
public class RecoveryWorker {

    private final SagaRecoveryService service;

    public RecoveryWorker(SagaRecoveryService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery.interval}")
    public void run() {
        service.recoverDue();
    }
}
