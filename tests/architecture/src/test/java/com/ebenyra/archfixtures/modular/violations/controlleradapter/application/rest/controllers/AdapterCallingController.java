package com.ebenyra.archfixtures.modular.violations.controlleradapter.application.rest.controllers;

import com.ebenyra.archfixtures.modular.violations.controlleradapter.dataaccess.tally.adapters.TallyStore;

public final class AdapterCallingController {

    public long read(TallyStore store) {
        return store.total();
    }
}
