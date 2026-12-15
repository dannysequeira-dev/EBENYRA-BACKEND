package com.ebenyra.transactions.domain.service.mappers;

import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.Backlog;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.PendingOperation;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedOperation;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedOperation;
import com.ebenyra.transactions.domain.service.dto.response.BacklogView;
import com.ebenyra.transactions.domain.service.dto.response.OperationStatusView;
import com.ebenyra.transactions.domain.service.dto.response.OperationTypeView;
import com.ebenyra.transactions.domain.service.dto.response.OperationView;
import com.ebenyra.transactions.domain.service.dto.response.PendingOperationView;
import com.ebenyra.transactions.domain.service.dto.response.RecordedOperationView;
import com.ebenyra.transactions.domain.service.dto.response.ReservationStateView;
import com.ebenyra.transactions.domain.service.dto.response.StepView;
import com.ebenyra.transactions.domain.service.dto.response.UnfinishedOperationView;

/** Domain values to the views that inbound code is given. */
public final class MoneyViews {

    private MoneyViews() {}

    /**
     * The constant of the same name, or null for an absent one. The constant names of the contracts and of the domain
     * are the same by construction, and a test of the mapper states it.
     */
    private static <T extends Enum<T>> T named(Enum<?> source, Class<T> target) {
        return source == null ? null : Enum.valueOf(target, source.name());
    }

    /** A stored operation, with the state of its reservation when it has one. */
    public static OperationView of(MoneyOperation operation, ReservationState reservationState) {
        return new OperationView(
                operation.id(),
                named(operation.type(), OperationTypeView.class),
                named(operation.status(), OperationStatusView.class),
                // Pending reasons are transient diagnostics, not outcomes.
                operation.status() == OperationStatus.REJECTED ? operation.statusReason() : null,
                operation.recoveryBlocked(),
                operation.walletId(),
                operation.reservationId(),
                named(reservationState, ReservationStateView.class),
                operation.amount().toAmountString(),
                operation.currency().code(),
                operation.journalId());
    }

    public static BacklogView of(Backlog backlog) {
        return new BacklogView(backlog.pending(), backlog.blocked(), backlog.oldestPendingSeconds());
    }

    public static PendingOperationView of(PendingOperation operation) {
        return new PendingOperationView(operation.operationId(), operation.blocked());
    }

    public static RecordedOperationView of(RecordedOperation operation) {
        return new RecordedOperationView(
                operation.operationId(),
                named(operation.type(), OperationTypeView.class),
                named(operation.status(), OperationStatusView.class),
                named(operation.step(), StepView.class),
                operation.blocked(),
                operation.reservationId(),
                operation.payloadHash(),
                operation.journalId(),
                operation.identityVersion(),
                operation.completedSteps());
    }

    public static UnfinishedOperationView of(UnfinishedOperation operation) {
        return new UnfinishedOperationView(
                operation.operationId(),
                named(operation.type(), OperationTypeView.class),
                named(operation.step(), StepView.class),
                operation.recoveryBlocked(),
                operation.lastReason(),
                operation.attempts(),
                operation.walletId(),
                operation.createdAt(),
                operation.pendingResumeRequestId());
    }
}
