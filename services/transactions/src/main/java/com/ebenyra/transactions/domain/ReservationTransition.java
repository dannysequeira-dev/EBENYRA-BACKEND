package com.ebenyra.transactions.domain;

/** A conditional move of a reservation. It arbitrates competing decisions. */
public record ReservationTransition(ReservationState from, ReservationState to) {}
