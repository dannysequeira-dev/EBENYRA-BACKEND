package com.ebenyra.archfixtures.violations.configport.application;

import com.ebenyra.archfixtures.violations.configport.application.port.WiredStore;

public final class WiredUseCase {

    public long run(WiredStore store) {
        return store.read();
    }
}
