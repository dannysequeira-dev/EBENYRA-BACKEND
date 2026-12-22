package com.ebenyra.archfixtures.modular.violations.containerworks.container.configuration;

import com.ebenyra.archfixtures.modular.violations.containerworks.domain.service.ports.dataaccess.SeedRepository;

public final class WorkingConfiguration {

    public void start(SeedRepository seeds) {
        seeds.seed();
    }
}
