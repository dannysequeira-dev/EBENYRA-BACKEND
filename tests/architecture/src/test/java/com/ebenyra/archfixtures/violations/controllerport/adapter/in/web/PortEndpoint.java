package com.ebenyra.archfixtures.violations.controllerport.adapter.in.web;

import com.ebenyra.archfixtures.violations.controllerport.application.port.Store;

public final class PortEndpoint {

    private final Store store;

    public PortEndpoint(Store store) {
        this.store = store;
    }

    public long balance() {
        return store.read();
    }
}
