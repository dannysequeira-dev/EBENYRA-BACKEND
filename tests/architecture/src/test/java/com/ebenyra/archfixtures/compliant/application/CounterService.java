package com.ebenyra.archfixtures.compliant.application;

import com.ebenyra.archfixtures.compliant.application.port.CounterStore;
import com.ebenyra.archfixtures.compliant.domain.Counter;

public final class CounterService {

    private final CounterStore store;

    public CounterService(CounterStore store) {
        this.store = store;
    }

    public long increment() {
        Counter next = store.load().increment();
        store.save(next);
        return next.value();
    }
}
