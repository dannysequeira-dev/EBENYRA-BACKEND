package com.ebenyra.transactions.application;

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
    private final Duration lease;
    private final int batchSize;

    public SagaRecoveryService(MoneyOperations operations, SagaEngine engine, Duration lease, int batchSize) {
        this.operations = operations;
        this.engine = engine;
        this.lease = lease;
        this.batchSize = batchSize;
    }

    public void recoverDue() {
        for (int i = 0; i < batchSize; i++) {
            Optional<MoneyOperation> claimed = operations.claim(lease);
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
