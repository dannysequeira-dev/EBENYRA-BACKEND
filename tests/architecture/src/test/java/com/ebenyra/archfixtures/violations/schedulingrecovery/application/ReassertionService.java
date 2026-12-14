package com.ebenyra.archfixtures.violations.schedulingrecovery.application;

public final class ReassertionService {

    public void reassert() {
        Thread.onSpinWait();
    }
}
