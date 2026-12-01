package com.ebenyra.recoverycontrol.domain;

import java.time.Duration;

/**
 * How long a lease may be relied on, and how long a database transaction of a service may last. The
 * second is a promise that the services must enforce.
 */
public record FenceTiming(Duration leaseTtl, Duration transactionTimeout) {

    private static final Duration MARGIN = Duration.ofSeconds(2);
    private static final Duration SHORTEST = Duration.ofSeconds(1);
    private static final Duration LONGEST = Duration.ofMinutes(1);

    public FenceTiming {
        requireBounded(leaseTtl);
        requireBounded(transactionTimeout);
    }

    private static void requireBounded(Duration value) {
        if (value == null || value.compareTo(SHORTEST) < 0 || value.compareTo(LONGEST) > 0) {
            throw new IllegalArgumentException("Fence times lie between one second and one minute");
        }
    }

    /**
     * After this long since an incident started, no lease given out before it is still valid and no
     * transaction admitted under one can still commit, also at a service that never answered.
     */
    public Duration quietPeriod() {
        return leaseTtl.plus(transactionTimeout).plus(MARGIN);
    }
}
