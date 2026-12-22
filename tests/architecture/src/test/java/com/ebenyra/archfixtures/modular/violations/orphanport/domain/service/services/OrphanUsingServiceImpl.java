package com.ebenyra.archfixtures.modular.violations.orphanport.domain.service.services;

import com.ebenyra.archfixtures.modular.violations.orphanport.domain.service.ports.output.OrphanNotifier;

public final class OrphanUsingServiceImpl {

    public void change(OrphanNotifier notifier) {
        notifier.changed();
    }
}
