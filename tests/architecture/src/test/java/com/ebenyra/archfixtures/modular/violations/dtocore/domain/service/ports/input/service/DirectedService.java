package com.ebenyra.archfixtures.modular.violations.dtocore.domain.service.ports.input.service;

import com.ebenyra.archfixtures.modular.violations.dtocore.domain.core.valueobjects.Direction;

public interface DirectedService {

    String steer(Direction direction);
}
