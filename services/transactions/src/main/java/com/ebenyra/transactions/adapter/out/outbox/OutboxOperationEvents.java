package com.ebenyra.transactions.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.application.port.OperationEvents;
import com.ebenyra.transactions.domain.OperationEvent;
import com.ebenyra.transactions.domain.OperationType;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Translates saga events to the versioned outbox contract of this producer. */
@Component
public class OutboxOperationEvents implements OperationEvents {

    private static final String AGGREGATE = "MoneyOperation";

    private final OutboxWriter outbox;

    public OutboxOperationEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    private record Fact(String type, long version, Map<String, Object> payload) {}

    @Override
    public void publish(Scope scope, UUID operationId, OperationEvent event) {
        Fact fact = switch (event) {
            case OperationEvent.Committed e -> finished("MoneyOperationCommitted", e.type(), e.currency());
            case OperationEvent.Rejected e -> finished("MoneyOperationRejected", e.type(), e.currency());
            case OperationEvent.RecoveryResumed e ->
                new Fact(
                        "MoneyOperationRecoveryResumed",
                        e.blockedEpoch() + 1,
                        Map.of("requestId", e.requestId().toString()));
        };
        outbox.append(scope, fact.type(), AGGREGATE, operationId, fact.version(), fact.payload());
    }

    private static Fact finished(String name, OperationType type, CurrencyUnit currency) {
        return new Fact(name, 1L, Map.of("type", type.name(), "currency", currency.code()));
    }
}
