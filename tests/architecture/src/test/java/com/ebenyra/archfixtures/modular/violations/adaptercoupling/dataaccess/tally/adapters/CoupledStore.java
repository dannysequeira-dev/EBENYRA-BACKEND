package com.ebenyra.archfixtures.modular.violations.adaptercoupling.dataaccess.tally.adapters;

import com.ebenyra.archfixtures.modular.violations.adaptercoupling.integration.notify.Notifier;

public final class CoupledStore {

    public void store(Notifier notifier) {
        notifier.changed();
    }
}
