package com.ebenyra.archfixtures.modular.violations.adapterinternals.dataaccess.tally.adapters;

import com.ebenyra.archfixtures.modular.violations.adapterinternals.domain.service.services.TallyServiceImpl;

public final class ImplReadingStore {

    public long read(TallyServiceImpl service) {
        return service.total();
    }
}
