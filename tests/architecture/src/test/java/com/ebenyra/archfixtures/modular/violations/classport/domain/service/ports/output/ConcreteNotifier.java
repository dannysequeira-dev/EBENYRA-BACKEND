package com.ebenyra.archfixtures.modular.violations.classport.domain.service.ports.output;

public final class ConcreteNotifier {

    public void changed() {
        Thread.onSpinWait();
    }
}
