package com.ebenyra.archfixtures.modular.violations.implname.domain.service.services;

import com.ebenyra.archfixtures.modular.violations.implname.domain.service.ports.input.service.NamedApplicationService;

public final class DefaultNamedService implements NamedApplicationService {

    @Override
    public long total() {
        return 1;
    }
}
