package com.ebenyra.transactions.domain.core.events;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.util.UUID;

/** The facts of the money sagas. */
public sealed interface OperationEvent {

    record Committed(OperationType type, CurrencyUnit currency) implements OperationEvent {}

    record Rejected(OperationType type, CurrencyUnit currency) implements OperationEvent {}

    record RecoveryResumed(UUID requestId, long blockedEpoch) implements OperationEvent {}
}
