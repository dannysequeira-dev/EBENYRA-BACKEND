package com.ebenyra.archfixtures.compliant.adapter.in.web;

import com.ebenyra.archfixtures.compliant.application.CounterService;

public final class CounterEndpoint {

    private final CounterService counters;

    public CounterEndpoint(CounterService counters) {
        this.counters = counters;
    }

    public long increment() {
        return counters.increment();
    }
}
