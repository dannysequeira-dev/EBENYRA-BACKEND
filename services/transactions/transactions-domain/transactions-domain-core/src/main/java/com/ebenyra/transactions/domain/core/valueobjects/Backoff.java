package com.ebenyra.transactions.domain.core.valueobjects;

import java.time.Duration;

/** The delay before an unknown outcome is tried again: doubling, up to a ceiling. */
public record Backoff(Duration initial, Duration max) {

    public Duration delay(int attempts) {
        long factor = 1L << Math.min(Math.max(attempts, 0), 16);
        Duration delay = initial.multipliedBy(factor);
        return delay.compareTo(max) > 0 ? max : delay;
    }
}
