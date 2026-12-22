package com.ebenyra.transactions.domain.service.saga;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.events.OperationEvent;
import com.ebenyra.transactions.domain.core.valueobjects.Backoff;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.SagaDecision;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import com.ebenyra.transactions.domain.service.mappers.OperationMessages;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.SagaSteps;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives a leased operation forward. Remote calls run outside any database transaction; each result
 * is then recorded in one local transaction guarded by the lease epoch.
 */
public final class SagaEngine {

    private static final Logger LOG = LoggerFactory.getLogger(SagaEngine.class);

    private final MoneyOperations operations;
    private final Reservations reservations;
    private final SagaSteps steps;
    private final OperationEvents events;
    private final MoneyMetrics metrics;
    private final UnitOfWork transaction;
    private final Backoff backoff;
    private final Duration lease;

    public SagaEngine(
            MoneyOperations operations,
            Reservations reservations,
            SagaSteps steps,
            OperationEvents events,
            MoneyMetrics metrics,
            UnitOfWork transaction,
            Backoff backoff,
            Duration lease,
            Duration readTimeout) {
        if (lease.compareTo(readTimeout.multipliedBy(2)) < 0) {
            throw new IllegalStateException("The lease must be at least twice the downstream read timeout");
        }
        this.operations = operations;
        this.reservations = reservations;
        this.steps = steps;
        this.events = events;
        this.metrics = metrics;
        this.transaction = transaction;
        this.backoff = backoff;
        this.lease = lease;
    }

    /**
     * Advances until the operation is final, blocked, unknown or fenced. Never throws: a failure
     * leaves the persisted operation pending, to be recovered once the lease expires.
     */
    public void drive(MoneyOperation leased) {
        MoneyOperation operation = leased;
        try {
            while (operation.status() == OperationStatus.PENDING && !operation.recoveryBlocked()) {
                StepResult result = steps.execute(operation, operation.command());
                if (!record(operation, operation.decide(result))) {
                    return;
                }
                // The next step needs the journal and the attempts as persisted.
                operation = operations.require(operation.id());
            }
        } catch (RuntimeException e) {
            LOG.error("Saga attempt failed; operation {} stays pending", operation.id(), e);
            metrics.sagaAttemptFailed(operation.type());
            postpone(operation);
        }
    }

    private void postpone(MoneyOperation operation) {
        try {
            transaction.admittedRun(
                    AdmissionMode.RECORD,
                    () -> operations.defer(operation, "ATTEMPT_FAILED", backoff.delay(operation.attempts())));
        } catch (RuntimeException e) {
            // The lease expires on its own, so the operation is still recovered.
            LOG.warn("Could not defer operation {}", operation.id(), e);
        }
    }

    /** Returns true when the saga should continue with its next step. */
    private boolean record(MoneyOperation operation, SagaDecision decision) {
        return switch (decision) {
            case SagaDecision.Advance advance -> advance(operation, advance);
            case SagaDecision.Reject reject -> {
                reject(operation, reject.reason());
                yield false;
            }
            case SagaDecision.Block block -> {
                block(operation, block.reason());
                yield false;
            }
            case SagaDecision.Retry retry -> {
                LOG.warn("Operation {} step {} outcome unknown: {}", operation.id(), operation.step(), retry.reason());
                transaction.admittedRun(
                        AdmissionMode.RECORD,
                        () -> operations.defer(operation, retry.reason(), backoff.delay(operation.attempts())));
                yield false;
            }
        };
    }

    private boolean advance(MoneyOperation operation, SagaDecision.Advance advance) {
        return transaction.admittedCall(AdmissionMode.RECORD, () -> {
            if (!operations.advance(operation, advance.next(), advance.journalId(), lease)) {
                return false;
            }
            operations.receipt(operation, advance.reference());
            if (advance.next() == Step.DONE) {
                finish(operation, OperationStatus.SUCCEEDED);
            }
            return true;
        });
    }

    private void reject(MoneyOperation operation, String reason) {
        transaction.admittedRun(AdmissionMode.RECORD, () -> {
            if (operations.reject(operation, reason)) {
                finish(operation, OperationStatus.REJECTED);
            }
        });
    }

    private void block(MoneyOperation operation, String reason) {
        if (transaction.admittedCall(AdmissionMode.RECORD, () -> operations.block(operation, reason))) {
            LOG.error(
                    "Operation {} is blocked at step {} and needs resolution: {}",
                    operation.id(),
                    operation.step(),
                    reason);
        }
    }

    /** The operation, its reservation and its fact end together, or not at all. */
    private void finish(MoneyOperation operation, OperationStatus outcome) {
        if (operation.reservationId() != null) {
            var transition = operation.settlement(
                    outcome,
                    () -> operations.require(operation.originalOperationId()).type());
            if (!reservations.move(operation.reservationId(), transition)) {
                throw new IllegalStateException(
                        "Reservation " + operation.reservationId() + " is not in " + transition.from());
            }
        }
        events.publish(
                operation.scope(),
                OperationMessages.of(
                        operation.id(),
                        outcome == OperationStatus.SUCCEEDED
                                ? new OperationEvent.Committed(operation.type(), operation.currency())
                                : new OperationEvent.Rejected(operation.type(), operation.currency())));
        metrics.operationFinished(operation.type(), outcome);
    }
}
