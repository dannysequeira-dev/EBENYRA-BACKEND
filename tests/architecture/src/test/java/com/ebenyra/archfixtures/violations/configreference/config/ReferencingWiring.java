package com.ebenyra.archfixtures.violations.configreference.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Consumer;

public final class ReferencingWiring {

    public Consumer<Runnable> runner(UnitOfWork transaction) {
        return transaction::run;
    }
}
