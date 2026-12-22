package com.ebenyra.archfixtures.violations.strayscheduler.adapter.in.web;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class SelfSchedulingEndpoint {

    public void start(ScheduledExecutorService executor) {
        executor.scheduleWithFixedDelay(Thread::onSpinWait, 1, 1, TimeUnit.SECONDS);
    }
}
