package com.ebenyra.archfixtures.modular.violations.controllerimpl.application.rest.controllers;

import com.ebenyra.archfixtures.modular.violations.controllerimpl.domain.service.services.CountingServiceImpl;

public final class ImplCallingController {

    public long count(CountingServiceImpl service) {
        return service.count();
    }
}
