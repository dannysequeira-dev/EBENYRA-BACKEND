package com.ebenyra.archfixtures.modular.violations.cycle.domain.service.mappers;

import com.ebenyra.archfixtures.modular.violations.cycle.domain.service.services.Chicken;

public final class Egg {

    public Chicken hatch() {
        return new Chicken();
    }
}
