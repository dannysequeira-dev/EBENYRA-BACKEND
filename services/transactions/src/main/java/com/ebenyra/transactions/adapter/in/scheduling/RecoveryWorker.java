package com.ebenyra.transactions.adapter.in.scheduling;

import com.ebenyra.transactions.application.SagaRecoveryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Schedules the recovery of operations whose lease expired. */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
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
