package com.ebenyra.transactions;

import com.ebenyra.platform.Outbox;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drives a leased operation forward. Remote calls run outside any database transaction; each result
 * is then recorded in one local transaction guarded by the lease epoch.
 */
@Component
public final class SagaEngine {

    private static final Logger LOG = LoggerFactory.getLogger(SagaEngine.class);

    private final OperationStore store;
    private final DownstreamClient downstream;
    private final TransactionTemplate transaction;
    private final Outbox outbox;
    private final RecoveryProperties recovery;
    private final MeterRegistry meters;

    public SagaEngine(
            OperationStore store,
            DownstreamClient downstream,
            TransactionTemplate transaction,
            Outbox outbox,
            RecoveryProperties recovery,
            DownstreamProperties timeouts,
            MeterRegistry meters) {
        if (recovery.lease().compareTo(timeouts.readTimeout().multipliedBy(2)) < 0) {
            throw new IllegalStateException("The lease must be at least twice the downstream read timeout");
        }
        this.store = store;
        this.downstream = downstream;
        this.transaction = transaction;
        this.outbox = outbox;
        this.recovery = recovery;
        this.meters = meters;
        Gauge.builder("ebenyra.money.operations.pending", store, s -> s.counts().pending())
                .register(meters);
        Gauge.builder("ebenyra.money.operations.blocked", store, s -> s.counts().blocked())
                .register(meters);
        Gauge.builder(
                        "ebenyra.money.operations.oldest.pending.seconds",
                        store,
                        s -> s.counts().oldestPendingSeconds())
                .register(meters);
    }

    /**
     * Advances until the operation is final, blocked, unknown or fenced. Never throws: a failure
     * leaves the persisted operation pending, to be recovered once the lease expires.
     */
    public void drive(Operation leased) {
        Operation operation = leased;
        try {
            while (operation.status() == OperationStatus.PENDING && !operation.recoveryBlocked()) {
                StepResult result = downstream.execute(operation, operation.step());
                if (!record(operation, result)) {
                    return;
                }
                operation = store.require(operation.id());
            }
        } catch (RuntimeException e) {
            LOG.error("Saga attempt failed; operation {} stays pending", operation.id(), e);
            meters.counter(
                            "ebenyra.money.saga.failures",
                            "type",
                            operation.type().name())
                    .increment();
            postpone(operation);
        }
    }

    private void postpone(Operation operation) {
        try {
            store.defer(operation, "ATTEMPT_FAILED", recovery.backoff(operation.attempts()));
        } catch (RuntimeException e) {
            // The lease expires on its own, so the operation is still recovered.
            LOG.warn("Could not defer operation {}", operation.id(), e);
        }
    }

    /** Returns true when the saga should continue with its next step. */
    private boolean record(Operation operation, StepResult result) {
        return switch (result) {
            case StepResult.Applied applied -> applied(operation, applied);
            case StepResult.Refused refused -> refused(operation, refused.reason());
            case StepResult.Blocked blocked -> blocked(operation, blocked.reason());
            case StepResult.Unknown unknown -> {
                LOG.warn(
                        "Operation {} step {} outcome unknown: {}", operation.id(), operation.step(), unknown.reason());
                store.defer(operation, unknown.reason(), recovery.backoff(operation.attempts()));
                yield false;
            }
        };
    }

    private boolean applied(Operation operation, StepResult.Applied applied) {
        Step next = SagaPlan.next(operation.type(), operation.step(), operation.net());
        Boolean recorded = transaction.execute(status -> {
            if (!store.advance(operation, next, applied.journalId(), recovery.lease())) {
                return false;
            }
            store.receipt(operation, applied.reference());
            if (next == Step.DONE) {
                finish(operation, OperationStatus.SUCCEEDED);
            }
            return true;
        });
        return Boolean.TRUE.equals(recorded);
    }

    private boolean refused(Operation operation, String reason) {
        if (!SagaPlan.mayReject(operation.type(), operation.step(), operation.net())) {
            return blocked(operation, reason);
        }
        transaction.executeWithoutResult(status -> {
            if (store.reject(operation, reason)) {
                finish(operation, OperationStatus.REJECTED);
            }
        });
        return false;
    }

    private boolean blocked(Operation operation, String reason) {
        if (store.block(operation, reason)) {
            LOG.error(
                    "Operation {} is blocked at step {} and needs resolution: {}",
                    operation.id(),
                    operation.step(),
                    reason);
        }
        return false;
    }

    private void finish(Operation operation, OperationStatus outcome) {
        boolean succeeded = outcome == OperationStatus.SUCCEEDED;
        if (operation.reservationId() != null) {
            settleReservation(operation, succeeded);
        }
        outbox.append(
                operation.scope(),
                succeeded ? "MoneyOperationCommitted" : "MoneyOperationRejected",
                "MoneyOperation",
                operation.id(),
                1L,
                Map.of(
                        "type",
                        operation.type().name(),
                        "currency",
                        operation.currency().code()));
        meters.counter(
                        "ebenyra.money.operations.finished",
                        "type",
                        operation.type().name(),
                        "status",
                        outcome.name())
                .increment();
    }

    private void settleReservation(Operation operation, boolean succeeded) {
        ReservationState from;
        ReservationState to;
        switch (operation.type()) {
            case RESERVE -> {
                from = ReservationState.RESERVE_PENDING;
                to = succeeded ? ReservationState.RESERVED : ReservationState.RESERVE_REJECTED;
            }
            case FINALIZE_WIN -> {
                from = ReservationState.FINALIZE_PENDING;
                to = ReservationState.SETTLED_WIN;
            }
            case FINALIZE_LOSS -> {
                from = ReservationState.FINALIZE_PENDING;
                to = ReservationState.SETTLED_LOSS;
            }
            case FINALIZE_PAYOUT -> {
                from = ReservationState.FINALIZE_PENDING;
                to = ReservationState.SETTLED_PAYOUT;
            }
            case CANCEL -> {
                from = ReservationState.RELEASE_PENDING;
                to = ReservationState.VOIDED;
            }
            case REVERSE -> {
                from = ReservationState.REVERSAL_PENDING;
                // A refused reversal leaves the original settlement in force.
                to = succeeded ? ReservationState.REVERSED : settledState(operation);
            }
            default -> throw new IllegalStateException(operation.type() + " has no reservation");
        }
        if (!store.moveReservation(operation.reservationId(), from, to)) {
            throw new IllegalStateException("Reservation " + operation.reservationId() + " is not in " + from);
        }
    }

    private ReservationState settledState(Operation reversal) {
        return store.require(reversal.originalOperationId()).type() == OperationType.FINALIZE_WIN
                ? ReservationState.SETTLED_WIN
                : ReservationState.SETTLED_LOSS;
    }
}
