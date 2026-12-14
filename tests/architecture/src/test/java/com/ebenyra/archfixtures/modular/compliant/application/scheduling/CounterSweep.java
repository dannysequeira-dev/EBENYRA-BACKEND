package com.ebenyra.archfixtures.modular.compliant.application.scheduling;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import org.springframework.scheduling.annotation.Scheduled;

public final class CounterSweep {

    private final CounterApplicationService counters;

    public CounterSweep(CounterApplicationService counters) {
        this.counters = counters;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        counters.increment(new IncrementCommand("sweep"));
    }
}
