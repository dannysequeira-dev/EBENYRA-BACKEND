package com.ebenyra.archfixtures.modular.violations.unadmitted.domain.service.handlers;

import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Consumer;

public final class RunningHandler {

    public Consumer<Runnable> handle(UnitOfWork transaction) {
        return transaction::run;
    }
}
