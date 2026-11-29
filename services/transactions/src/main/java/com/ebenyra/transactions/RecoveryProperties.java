package com.ebenyra.transactions;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.recovery")
public record RecoveryProperties(
        boolean enabled,
        Duration interval,
        Duration lease,
        Duration backoffInitial,
        Duration backoffMax,
        int batchSize) {

    public Duration backoff(int attempts) {
        long factor = 1L << Math.min(Math.max(attempts, 0), 16);
        Duration delay = backoffInitial.multipliedBy(factor);
        return delay.compareTo(backoffMax) > 0 ? backoffMax : delay;
    }
}
