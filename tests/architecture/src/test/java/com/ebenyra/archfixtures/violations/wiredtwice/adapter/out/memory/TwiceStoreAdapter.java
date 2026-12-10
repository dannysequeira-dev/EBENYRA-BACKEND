package com.ebenyra.archfixtures.violations.wiredtwice.adapter.out.memory;

import com.ebenyra.archfixtures.violations.wiredtwice.application.port.TwiceStore;

public final class TwiceStoreAdapter implements TwiceStore {

    @Override
    public long read() {
        return 1;
    }
}
