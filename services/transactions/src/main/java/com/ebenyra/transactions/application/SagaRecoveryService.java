package com.ebenyra.transactions.application;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.domain.Backlog;
import com.ebenyra.transactions.domain.MoneyOperation;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Resumes operations whose lease expired, whether after an unknown outcome or a crash. */
public class SagaRecoveryService {

    private static final Logger LOG = LoggerFactory.getLogger(SagaRecoveryService.class);

    private final MoneyOperations operations;
    private final SagaEngine engine;
    private final UnitOfWork transaction;
    private final Duration lease;
    private final int batchSize;

    public SagaRecoveryService(
            MoneyOperations operations, SagaEngine engine, UnitOfWork transaction, Duration lease, int batchSize) {
        this.operations = operations;
        this.engine = engine;
        this.transaction = transaction;
        this.lease = lease;
        this.batchSize = batchSize;
    }

    /**
     * Claims due operations. A claim is new work, so it is admitted as regular work: while the service
     * is fenced it is refused and the worker waits for the next cycle.
     */
    public void recoverDue() {
        for (int i = 0; i < batchSize; i++) {
            Optional<MoneyOperation> claimed;
            try {
                claimed = transaction.admittedCall(AdmissionMode.REGULAR, () -> operations.claim(lease));
            } catch (Problem fenced) {
                LOG.info("Recovery waits: {}", fenced.code());
                return;
            }
            if (claimed.isEmpty()) {
                return;
            }
            LOG.info(
                    "Recovering operation {} at step {}",
                    claimed.get().id(),
                    claimed.get().step());
            engine.drive(claimed.get());
        }
    }

    public Backlog backlog() {
        return operations.backlog();
    }
}
