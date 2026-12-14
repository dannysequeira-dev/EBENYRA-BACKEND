package com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service;

import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.command.IncrementCommand;
import com.ebenyra.archfixtures.modular.compliant.domain.service.dto.response.CounterDto;

public interface CounterApplicationService {

    CounterDto increment(IncrementCommand command);
}
