package com.ebenyra.wallet.domain.service.mappers;

import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.events.WalletEvent;
import com.ebenyra.wallet.domain.service.dto.message.WalletMessage;
import java.util.Map;
import java.util.UUID;

/** What a decision did, as the versioned contract of this producer states it. */
public final class WalletMessages {

    private WalletMessages() {}

    public static WalletMessage of(Wallet after, WalletEvent event) {
        return switch (event) {
            case WalletEvent.FundsReserved e -> moved("FundsReserved", after, e.operationId());
            case WalletEvent.ReservationCaptured e -> moved("ReservationCaptured", after, e.operationId());
            case WalletEvent.FundsReleased e -> moved("FundsReleased", after, e.operationId());
            case WalletEvent.BalanceCredited e -> moved("WalletBalanceChanged", after, e.operationId());
            case WalletEvent.Frozen e ->
                message("WalletFrozen", after, Map.of("reason", e.reason().text()));
            case WalletEvent.FreezeReaffirmed e ->
                message(
                        "WalletFreezeReaffirmed",
                        after,
                        Map.of("reason", e.reason().text()));
            case WalletEvent.Unfrozen e ->
                message(
                        "WalletUnfrozen",
                        after,
                        Map.of("requestId", e.requestId().toString()));
        };
    }

    private static WalletMessage moved(String type, Wallet after, UUID operationId) {
        return message(
                type,
                after,
                Map.of(
                        "operationId",
                        operationId.toString(),
                        "currency",
                        after.currency().code()));
    }

    private static WalletMessage message(String type, Wallet after, Map<String, Object> payload) {
        return new WalletMessage(type, after.id(), after.version(), payload);
    }
}
