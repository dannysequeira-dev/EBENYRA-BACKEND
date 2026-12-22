package com.ebenyra.archfixtures.compliant.adapter.in.scheduling;

import com.ebenyra.archfixtures.compliant.application.SagaRecoveryService;
import org.springframework.scheduling.annotation.Scheduled;

public final class SagaRetryWorker {

    private final SagaRecoveryService service;

    public SagaRetryWorker(SagaRecoveryService service) {
        this.service = service;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        service.retryPending();
    }
}
