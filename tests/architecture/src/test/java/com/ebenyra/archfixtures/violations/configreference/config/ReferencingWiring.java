package com.ebenyra.archfixtures.violations.configreference.config;

import com.ebenyra.platform.core.UnitOfWork;
import java.util.function.Consumer;

public final class ReferencingWiring {

    public Consumer<Runnable> runner(UnitOfWork transaction) {
        return transaction::run;
    }
}
