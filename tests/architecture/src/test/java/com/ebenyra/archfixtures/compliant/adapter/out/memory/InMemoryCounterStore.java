package com.ebenyra.archfixtures.compliant.adapter.out.memory;

import com.ebenyra.archfixtures.compliant.application.port.CounterStore;
import com.ebenyra.archfixtures.compliant.domain.Counter;

public final class InMemoryCounterStore implements CounterStore {

    private Counter current = new Counter(0);

    @Override
    public Counter load() {
        return current;
    }

    @Override
    public void save(Counter counter) {
        current = counter;
    }
}
