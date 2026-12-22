package com.ebenyra.transactions.domain.core.valueobjects;

import java.time.Duration;
import java.util.Map;

/** The configured time-to-live of reservations. A product without one never expires. */
public record ReservationExpiry(Map<Product, Duration> timeToLive, int batchSize) {

    public ReservationExpiry {
        timeToLive = Map.copyOf(timeToLive);
    }
}
