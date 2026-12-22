package com.ebenyra.archfixtures.violations.impostorretry.adapter.in.scheduling;

import com.ebenyra.archfixtures.violations.impostorretry.application.SagaRecoveryService;

public final class ImpostorWorker {

    public void tick(SagaRecoveryService service) {
        service.retryPending();
    }
}
