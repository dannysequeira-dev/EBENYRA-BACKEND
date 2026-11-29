package com.ebenyra.archfixtures.compliant.config;

import com.ebenyra.archfixtures.compliant.adapter.in.web.CounterEndpoint;
import com.ebenyra.archfixtures.compliant.adapter.out.memory.InMemoryCounterStore;
import com.ebenyra.archfixtures.compliant.application.CounterService;

public final class CompliantWiring {

    public CounterEndpoint endpoint() {
        return new CounterEndpoint(new CounterService(new InMemoryCounterStore()));
    }
}
