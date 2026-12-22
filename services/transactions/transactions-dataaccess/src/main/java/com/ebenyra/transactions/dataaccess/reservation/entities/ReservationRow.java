package com.ebenyra.transactions.dataaccess.reservation.entities;

import java.util.UUID;

/** A {@code reservation} row, without its scope and its expiry instant. */
public record ReservationRow(
        UUID id,
        String caller,
        UUID walletId,
        String product,
        String currency,
        long amountMinor,
        String state,
        long version) {}
