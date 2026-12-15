package com.ebenyra.archfixtures.modular.violations.dtocore.application.rest.controllers;

import com.ebenyra.archfixtures.modular.violations.dtocore.domain.core.valueobjects.Direction;

public final class DirectedController {

    public String steer() {
        return Direction.UP.name();
    }
}
