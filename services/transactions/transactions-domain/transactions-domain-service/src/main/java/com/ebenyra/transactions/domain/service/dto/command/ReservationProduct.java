package com.ebenyra.transactions.domain.service.dto.command;

/**
 * The product of a reservation as a caller states it, with the names of the domain products in the same order, so that
 * a request body is read as before.
 */
public enum ReservationProduct {
    CASINO,
    CASHIER_WITHDRAWAL
}
