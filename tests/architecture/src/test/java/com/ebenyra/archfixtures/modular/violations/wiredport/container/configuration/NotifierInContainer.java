package com.ebenyra.archfixtures.modular.violations.wiredport.container.configuration;

import com.ebenyra.archfixtures.modular.violations.wiredport.domain.service.ports.output.WiredNotifier;

public final class NotifierInContainer implements WiredNotifier {

    @Override
    public void changed() {
        Thread.onSpinWait();
    }
}
