package com.ebenyra.transactions.domain.service.mappers;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.transactions.domain.core.events.OperationEvent;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.service.dto.message.OperationMessage;
import java.util.Map;
import java.util.UUID;

/** A saga fact, as the versioned contract of this producer states it. */
public final class OperationMessages {

    private OperationMessages() {}

    public static OperationMessage of(UUID operationId, OperationEvent event) {
        return switch (event) {
            case OperationEvent.Committed e -> finished("MoneyOperationCommitted", operationId, e.type(), e.currency());
            case OperationEvent.Rejected e -> finished("MoneyOperationRejected", operationId, e.type(), e.currency());
            case OperationEvent.RecoveryResumed e ->
                new OperationMessage(
                        "MoneyOperationRecoveryResumed",
                        operationId,
                        e.blockedEpoch() + 1,
                        Map.of("requestId", e.requestId().toString()));
        };
    }

    private static OperationMessage finished(String name, UUID operationId, OperationType type, CurrencyUnit currency) {
        return new OperationMessage(name, operationId, 1L, Map.of("type", type.name(), "currency", currency.code()));
    }
}
