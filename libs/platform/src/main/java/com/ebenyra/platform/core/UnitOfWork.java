package com.ebenyra.platform.core;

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
