package com.ebenyra.archfixtures.compliant.application.schedule;

import com.ebenyra.archfixtures.compliant.application.CounterService;

/** A schedule that only calls the ordinary use case, as a schedule should. */
public final class CounterSweep {

    private final CounterService counter;

    public CounterSweep(CounterService counter) {
        this.counter = counter;
    }

    public long tick() {
        return counter.increment();
    }
}
