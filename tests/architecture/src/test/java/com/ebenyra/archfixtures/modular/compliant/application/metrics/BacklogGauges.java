package com.ebenyra.archfixtures.modular.compliant.application.metrics;

import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;

public final class BacklogGauges {

    private final CounterApplicationService counters;

    public BacklogGauges(CounterApplicationService counters) {
        this.counters = counters;
    }

    public CounterApplicationService source() {
        return counters;
    }
}
