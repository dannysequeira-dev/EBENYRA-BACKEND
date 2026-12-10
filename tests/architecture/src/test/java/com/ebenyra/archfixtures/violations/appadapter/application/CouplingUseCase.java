package com.ebenyra.archfixtures.violations.appadapter.application;

import com.ebenyra.archfixtures.violations.appadapter.adapter.out.memory.ConcreteStore;

public final class CouplingUseCase {

    private final ConcreteStore store = new ConcreteStore();

    public long run() {
        return store.read();
    }
}
