package com.ebenyra.transactions.dataaccess.operation.mappers;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.dataaccess.operation.entities.MoneyOperationRow;
import com.ebenyra.transactions.dataaccess.operation.entities.ResumeRequestRow;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.ResumeRequest;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.Step;

/** Rows to domain types and back. Amounts are stored in minor units, enum constants by their names. */
public final class OperationRowMapper {

    private OperationRowMapper() {}

    public static MoneyOperation toDomain(MoneyOperationRow row) {
        return new MoneyOperation(
                row.id(),
                new Scope(row.tenantId(), row.bookId()),
                row.caller(),
                OperationType.valueOf(row.type()),
                row.idempotencyKey(),
                row.payloadHash(),
                row.walletId(),
                row.reservationId(),
                row.originalOperationId(),
                row.originalJournalId(),
                row.product() == null ? null : Product.valueOf(row.product()),
                CurrencyUnit.of(row.currency()),
                row.amountMinor(),
                row.captureMinor(),
                row.creditMinor(),
                row.journalId(),
                Step.valueOf(row.step()),
                OperationStatus.valueOf(row.status()),
                row.statusReason(),
                row.recoveryBlocked(),
                row.attempts(),
                row.leaseEpoch());
    }

    public static MoneyOperationRow toRow(MoneyOperation operation) {
        return new MoneyOperationRow(
                operation.id(),
                operation.scope().tenantId(),
                operation.scope().bookId(),
                operation.caller(),
                operation.type().name(),
                operation.idempotencyKey(),
                operation.payloadHash(),
                operation.walletId(),
                operation.reservationId(),
                operation.originalOperationId(),
                operation.originalJournalId(),
                operation.product() == null ? null : operation.product().name(),
                operation.currency().code(),
                operation.amountMinor(),
                operation.captureMinor(),
                operation.creditMinor(),
                operation.journalId(),
                operation.step().name(),
                operation.status().name(),
                operation.statusReason(),
                operation.recoveryBlocked(),
                operation.attempts(),
                operation.leaseEpoch());
    }

    public static ResumeRequest toDomain(ResumeRequestRow row) {
        return new ResumeRequest(row.id(), row.requestedBy());
    }
}
