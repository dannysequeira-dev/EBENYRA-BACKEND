package com.ebenyra.archfixtures.modular.violations.unusedport.dataaccess.tally.adapters;

import com.ebenyra.archfixtures.modular.violations.unusedport.domain.service.ports.dataaccess.UnusedRepository;

public final class UnusedStore implements UnusedRepository {

    @Override
    public long total() {
        return 1;
    }
}
