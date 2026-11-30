package com.ebenyra.archfixtures.violations.unusedport.adapter.out.memory;

import com.ebenyra.archfixtures.violations.unusedport.application.port.UnusedStore;

public final class UnusedStoreAdapter implements UnusedStore {

    @Override
    public long read() {
        return 1;
    }
}
