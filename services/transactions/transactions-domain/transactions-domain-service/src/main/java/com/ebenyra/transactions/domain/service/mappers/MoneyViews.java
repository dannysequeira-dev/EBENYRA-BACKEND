package com.ebenyra.transactions.domain.service.mappers;

import com.ebenyra.transactions.domain.core.valueobjects.Backlog;
import com.ebenyra.transactions.domain.core.valueobjects.PendingOperation;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedOperation;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedOperation;
import com.ebenyra.transactions.domain.service.dto.response.BacklogView;
import com.ebenyra.transactions.domain.service.dto.response.PendingOperationView;
import com.ebenyra.transactions.domain.service.dto.response.RecordedOperationView;
import com.ebenyra.transactions.domain.service.dto.response.UnfinishedOperationView;

/** Domain values to the views that inbound code is given. */
public final class MoneyViews {

    private MoneyViews() {}

    public static BacklogView of(Backlog backlog) {
        return new BacklogView(backlog.pending(), backlog.blocked(), backlog.oldestPendingSeconds());
    }

    public static PendingOperationView of(PendingOperation operation) {
        return new PendingOperationView(operation.operationId(), operation.blocked());
    }

    public static RecordedOperationView of(RecordedOperation operation) {
        return new RecordedOperationView(
                operation.operationId(),
                operation.type(),
                operation.status(),
                operation.step(),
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
                operation.type(),
                operation.step(),
                operation.recoveryBlocked(),
                operation.lastReason(),
                operation.attempts(),
                operation.walletId(),
                operation.createdAt(),
                operation.pendingResumeRequestId());
    }
}
