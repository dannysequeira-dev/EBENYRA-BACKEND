package com.ebenyra.archfixtures.modular.compliant.application.rest.controllers;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class CounterController {

    private final CounterApplicationService counters;

    public CounterController(CounterApplicationService counters) {
        this.counters = counters;
    }

    @PostMapping("/counters")
    public CounterDto increment(IncrementCommand command) {
        return counters.increment(command);
    }
}
