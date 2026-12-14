package com.ebenyra.wallet.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.WalletEventPublisher;
import com.ebenyra.wallet.domain.Wallet;
import com.ebenyra.wallet.domain.WalletEvent;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Translates wallet events to the versioned outbox contract of this producer. */
@Component
public class OutboxWalletEventPublisher implements WalletEventPublisher {

    private static final String AGGREGATE = "Wallet";

    private final OutboxWriter outbox;

    public OutboxWalletEventPublisher(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    private record Fact(String type, Map<String, Object> payload) {}

    @Override
    public void publish(Scope scope, Wallet after, WalletEvent event) {
        Fact fact = fact(after, event);
        outbox.append(scope, fact.type(), AGGREGATE, after.id(), after.version(), fact.payload());
    }

    private static Fact fact(Wallet after, WalletEvent event) {
        return switch (event) {
            case WalletEvent.FundsReserved e -> moved("FundsReserved", after, e.operationId());
            case WalletEvent.ReservationCaptured e -> moved("ReservationCaptured", after, e.operationId());
            case WalletEvent.FundsReleased e -> moved("FundsReleased", after, e.operationId());
            case WalletEvent.BalanceCredited e -> moved("WalletBalanceChanged", after, e.operationId());
            case WalletEvent.Frozen e ->
                new Fact("WalletFrozen", Map.of("reason", e.reason().text()));
            case WalletEvent.FreezeReaffirmed e ->
                new Fact("WalletFreezeReaffirmed", Map.of("reason", e.reason().text()));
            case WalletEvent.Unfrozen e ->
                new Fact("WalletUnfrozen", Map.of("requestId", e.requestId().toString()));
        };
    }

    private static Fact moved(String type, Wallet after, UUID operationId) {
        return new Fact(
                type,
                Map.of(
                        "operationId",
                        operationId.toString(),
                        "currency",
                        after.currency().code()));
    }
}
