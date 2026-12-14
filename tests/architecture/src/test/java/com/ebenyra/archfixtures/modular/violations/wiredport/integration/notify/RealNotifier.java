package com.ebenyra.archfixtures.modular.violations.wiredport.integration.notify;

import com.ebenyra.archfixtures.modular.violations.wiredport.domain.service.ports.output.WiredNotifier;

public final class RealNotifier implements WiredNotifier {

    @Override
    public void changed() {
        Thread.onSpinWait();
    }
}
