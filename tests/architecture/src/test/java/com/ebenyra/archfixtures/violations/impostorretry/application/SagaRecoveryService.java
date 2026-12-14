package com.ebenyra.archfixtures.violations.impostorretry.application;

public final class SagaRecoveryService {

    public void retryPending() {
        Thread.onSpinWait();
    }
}
