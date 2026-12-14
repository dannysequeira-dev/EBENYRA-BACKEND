package com.ebenyra.archfixtures.violations.metascheduler.adapter.in.web;

public final class MetaScheduledEndpoint {

    @Hourly
    public void tick() {
        Thread.onSpinWait();
    }
}
