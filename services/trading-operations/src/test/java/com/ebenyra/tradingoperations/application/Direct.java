package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Function;
import java.util.function.Supplier;

/** Runs the work at once; this service admits nothing under a recovery fence. */
final class Direct implements UnitOfWork {

    @Override
    public <T> T required(Function<Transaction, T> work) {
        return work.apply(() -> {});
    }

    @Override
    public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
        throw new IllegalStateException("No recovery fence here");
    }

    @Override
    public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
        throw new IllegalStateException("No recovery fence here");
    }

    @Override
    public <T> T readOnly(Supplier<T> work) {
        return work.get();
    }

    @Override
    public <T> T snapshot(Supplier<T> work) {
        return work.get();
    }
}
