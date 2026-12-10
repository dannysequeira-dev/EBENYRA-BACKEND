package com.ebenyra.archfixtures.violations.wiredtwice.application;

import com.ebenyra.archfixtures.violations.wiredtwice.application.port.TwiceStore;

public final class TwiceUseCase {

    public long run(TwiceStore store) {
        return store.read();
    }
}
