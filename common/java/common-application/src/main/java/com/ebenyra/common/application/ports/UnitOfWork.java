package com.ebenyra.common.application.ports;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The local transaction boundary of a use case. Work joins a transaction that is already open. A
 * runtime failure rolls it back. No remote call may happen inside.
 */
public interface UnitOfWork {

    /** The open transaction, as far as the work may influence it. */
    interface Transaction {

        /** Discards every change of the transaction without raising a failure. */
        void rollbackOnly();
    }

    <T> T required(Function<Transaction, T> work);

    /**
     * A write transaction whose first action is admission under the recovery fence. A service has a
     * gate and the database refuses a write without one, so every change of a financial table goes
     * through this.
     *
     * @throws IllegalStateException in a service that has no gate
     */
    <T> T admitted(AdmissionMode mode, Function<Transaction, T> work);

    default <T> T admittedCall(AdmissionMode mode, Supplier<T> work) {
        return admitted(mode, transaction -> work.get());
    }

    default void admittedRun(AdmissionMode mode, Runnable work) {
        admitted(mode, transaction -> {
            work.run();
            return null;
        });
    }

    <T> T readOnly(Supplier<T> work);

    /** Read only, with every read describing the same instant. */
    <T> T snapshot(Supplier<T> work);

    default <T> T call(Supplier<T> work) {
        return required(transaction -> work.get());
    }

    default void run(Runnable work) {
        required(transaction -> {
            work.run();
            return null;
        });
    }
}
