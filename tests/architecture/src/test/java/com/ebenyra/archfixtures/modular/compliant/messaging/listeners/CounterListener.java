package com.ebenyra.archfixtures.modular.compliant.messaging.listeners;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import com.ebenyra.archfixtures.modular.compliant.messaging.messages.inbound.CounterRequested;

public final class CounterListener {

    private final CounterApplicationService counters;

    public CounterListener(CounterApplicationService counters) {
        this.counters = counters;
    }

    public void on(CounterRequested message) {
        counters.increment(new IncrementCommand(message.counterId()));
    }
}
