package com.ebenyra.archfixtures.modular.violations.wiredport.domain.service.services;

import com.ebenyra.archfixtures.modular.violations.wiredport.domain.service.ports.output.WiredNotifier;

public final class WiredUsingServiceImpl {

    public void change(WiredNotifier notifier) {
        notifier.changed();
    }
}
