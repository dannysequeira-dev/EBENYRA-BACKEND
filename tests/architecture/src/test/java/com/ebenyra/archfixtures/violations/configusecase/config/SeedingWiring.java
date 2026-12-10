package com.ebenyra.archfixtures.violations.configusecase.config;

import com.ebenyra.archfixtures.violations.configusecase.application.port.SeedStore;

public final class SeedingWiring {

    public void seed(SeedStore store) {
        store.save(1);
    }
}
