package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The reservations of money operations. */
public interface Reservations {

    record Expired(Scope scope, Reservation reservation) {}

    /** @param timeToLive absent when the reservation never expires */
    void create(Scope scope, Reservation reservation, Duration timeToLive);

    Optional<Reservation> find(Scope scope, String caller, UUID id);

    /** Every reservation against a wallet, for reconciliation, whoever owns it. */
    List<Reservation> ofWallet(Scope scope, UUID walletId);

    /** Confirmed, undecided reservations whose own time-to-live has passed. */
    List<Expired> expired(Product product, int limit);

    /** False when the reservation is not in the state the transition starts from. */
    boolean move(UUID id, ReservationTransition transition);
}
