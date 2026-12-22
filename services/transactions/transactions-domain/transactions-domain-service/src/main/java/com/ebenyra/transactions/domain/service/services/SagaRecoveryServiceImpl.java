package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.service.dto.response.BacklogView;
import com.ebenyra.transactions.domain.service.mappers.MoneyViews;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService;
import com.ebenyra.transactions.domain.service.saga.SagaEngine;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Resumes operations whose lease expired, whether after an unknown outcome or a crash. */
public class SagaRecoveryServiceImpl implements SagaRecoveryService {

    private static final Logger LOG = LoggerFactory.getLogger(SagaRecoveryServiceImpl.class);

    private final MoneyOperations operations;
    private final SagaEngine engine;
    private final UnitOfWork transaction;
    private final Duration lease;
    private final int batchSize;

    public SagaRecoveryServiceImpl(
            MoneyOperations operations, SagaEngine engine, UnitOfWork transaction, Duration lease, int batchSize) {
        this.operations = operations;
        this.engine = engine;
        this.transaction = transaction;
        this.lease = lease;
        this.batchSize = batchSize;
    }

    @Override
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

    @Override
    public BacklogView backlog() {
        return MoneyViews.of(operations.backlog());
    }
}
