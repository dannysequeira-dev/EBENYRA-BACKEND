package com.ebenyra.archfixtures.modular.violations.cycle.domain.service.services;

import com.ebenyra.archfixtures.modular.violations.cycle.domain.service.mappers.Egg;

public final class Chicken {

    public Egg lay() {
        return new Egg();
    }
}
