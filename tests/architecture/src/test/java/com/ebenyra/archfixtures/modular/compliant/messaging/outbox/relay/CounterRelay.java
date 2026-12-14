package com.ebenyra.archfixtures.modular.compliant.messaging.outbox.relay;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import org.springframework.scheduling.annotation.Scheduled;

public final class CounterRelay {

    private final CounterApplicationService counters;

    public CounterRelay(CounterApplicationService counters) {
        this.counters = counters;
    }

    @Scheduled(fixedDelay = 1000)
    public void relay() {
        counters.increment(new IncrementCommand("relay"));
    }
}
