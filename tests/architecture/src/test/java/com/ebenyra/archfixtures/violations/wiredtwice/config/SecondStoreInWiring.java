package com.ebenyra.archfixtures.violations.wiredtwice.config;

import com.ebenyra.archfixtures.violations.wiredtwice.application.port.TwiceStore;

public final class SecondStoreInWiring implements TwiceStore {

    @Override
    public long read() {
        return 2;
    }
}
