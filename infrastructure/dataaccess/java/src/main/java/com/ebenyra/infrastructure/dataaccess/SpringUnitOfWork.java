package com.ebenyra.infrastructure.dataaccess;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Declarative transaction semantics (required propagation) without annotating the use case. */
public final class SpringUnitOfWork implements UnitOfWork {

    private final TransactionTemplate writing;
    private final TransactionTemplate reading;
    private final TransactionTemplate snapshotting;

    private final AdmissionGate gate;

    /**
     * @param gate the admission gate of the service, or null for a service that has none
     */
    public SpringUnitOfWork(PlatformTransactionManager manager, AdmissionGate gate) {
        this.gate = gate;
        this.writing = new TransactionTemplate(manager);
        this.reading = new TransactionTemplate(manager);
        this.reading.setReadOnly(true);
        this.snapshotting = new TransactionTemplate(manager);
        this.snapshotting.setReadOnly(true);
        this.snapshotting.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    @Override
    public <T> T required(Function<Transaction, T> work) {
        return writing.execute(status -> work.apply(status::setRollbackOnly));
    }

    @Override
    public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
        if (gate == null) {
            throw new IllegalStateException("This service has no admission gate");
        }
        return writing.execute(status -> {
            gate.admit(mode);
            return work.apply(status::setRollbackOnly);
        });
    }

    @Override
    public <T> T readOnly(Supplier<T> work) {
        return reading.execute(status -> work.get());
    }

    @Override
    public <T> T snapshot(Supplier<T> work) {
        return snapshotting.execute(status -> work.get());
    }
}
