package com.ebenyra.archfixtures.violations.configport.config;

import com.ebenyra.archfixtures.violations.configport.application.port.WiredStore;

public final class StoreInWiring implements WiredStore {

    @Override
    public long read() {
        return 1;
    }
}
