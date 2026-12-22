package com.ebenyra.archfixtures.modular.violations.controllercore.application.rest.controllers;

import com.ebenyra.archfixtures.modular.violations.controllercore.domain.core.entities.Tally;

public final class AggregateReadingController {

    public long read(Tally tally) {
        return tally.total();
    }
}
