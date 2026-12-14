package com.ebenyra.archfixtures.compliant.application;

/** The ordinary retry of pending saga steps, which a schedule may drive although its name says recovery. */
public final class SagaRecoveryService {

    private long retried;

    public long retryPending() {
        return ++retried;
    }
}
