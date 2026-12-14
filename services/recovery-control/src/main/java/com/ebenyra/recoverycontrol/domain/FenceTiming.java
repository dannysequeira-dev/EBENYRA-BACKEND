package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.recoverytrust.FenceTimeouts;
import java.time.Duration;

/**
 * How long a lease may be relied on, and how long a database transaction of a service may last. The
 * second is a promise that the services enforce: the quiet period counts on it, so a configured value
 * below what the services enforce is refused.
 */
public record FenceTiming(Duration leaseTtl, Duration transactionTimeout) {

    private static final Duration MARGIN = Duration.ofSeconds(2);
    private static final Duration SHORTEST = Duration.ofSeconds(1);
    private static final Duration LONGEST = Duration.ofMinutes(1);

    public FenceTiming {
        requireBounded(leaseTtl);
        requireBounded(transactionTimeout);
        if (transactionTimeout.compareTo(FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT) < 0) {
            throw new IllegalArgumentException("The transaction timeout is at least that of the services ("
                    + FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT + "), or the quiet period would end too early");
        }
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
