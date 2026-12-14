package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.service.dto.command.DecisionType;
import com.ebenyra.transactions.domain.service.dto.command.ReservationProduct;
import com.ebenyra.transactions.domain.service.dto.response.OperationView;
import com.ebenyra.transactions.domain.service.dto.response.PendingOperationView;
import com.ebenyra.transactions.domain.service.dto.response.RecordedOperationView;
import com.ebenyra.transactions.domain.service.dto.response.WalletObligations;
import java.util.List;
import java.util.UUID;

/** Accepts monetary intents and answers for them. */
public interface MoneyService {

    OperationView deposit(Actor caller, Scope scope, String key, UUID walletId, Money amount);

    OperationView reserve(
            Actor caller, Scope scope, String key, UUID walletId, ReservationProduct product, Money amount);

    /**
     * Finalizes or cancels a reservation. {@code stated} is the gross return of a win, the loss of a
     * loss, and null for payout and cancel. It is not guarded: an existing obligation must remain
     * settleable after logout or exclusion.
     */
    OperationView decide(Actor caller, Scope scope, String key, UUID reservationId, DecisionType type, Money stated);

    /**
     * Cancels an expired reservation on behalf of its owner. It competes at the commit decision
     * point like any other decision.
     */
    void expire(Scope scope, Reservation reservation);

    /** A linked compensating reversal of a casino settlement. Journals are never edited. */
    OperationView reverse(Actor caller, Scope scope, String key, UUID originalId, String reason);

    OperationView get(Actor caller, Scope scope, UUID operationId);

    /** The operations of a wallet that are still in flight, for reconciliation. */
    List<PendingOperationView> inFlight(Scope scope, UUID walletId);

    /** Every operation of a wallet as recorded, for the recovery evidence of reconciliation. */
    List<RecordedOperationView> recordedOperations(Scope scope, UUID walletId);

    /** The wallets that this service holds operations for, for the recovery evidence of reconciliation. */
    List<UUID> walletsWithOperations(Scope scope, UUID after, int limit);

    /** What reconciliation compares the Wallet holds with. */
    WalletObligations obligations(Scope scope, UUID walletId);
}
