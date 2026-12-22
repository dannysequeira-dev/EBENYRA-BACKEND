package com.ebenyra.transactions.dataaccess.reservation.mappers;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.transactions.dataaccess.reservation.entities.ReservationRow;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;

/** Rows to domain types and back. Amounts are stored in minor units, enum constants by their names. */
public final class ReservationRowMapper {

    private ReservationRowMapper() {}

    public static Reservation toDomain(ReservationRow row) {
        return new Reservation(
                row.id(),
                row.caller(),
                row.walletId(),
                Product.valueOf(row.product()),
                CurrencyUnit.of(row.currency()),
                row.amountMinor(),
                ReservationState.valueOf(row.state()),
                row.version());
    }

    public static ReservationRow toRow(Reservation reservation) {
        return new ReservationRow(
                reservation.id(),
                reservation.caller(),
                reservation.walletId(),
                reservation.product().name(),
                reservation.currency().code(),
                reservation.amountMinor(),
                reservation.state().name(),
                reservation.version());
    }
}
