package com.ebenyra.archfixtures.violations.portsplural.adapter.out.memory;

import com.ebenyra.archfixtures.violations.portsplural.application.ports.PluralStore;

public final class PluralStoreAdapter implements PluralStore {

    @Override
    public long read() {
        return 1;
    }
}
