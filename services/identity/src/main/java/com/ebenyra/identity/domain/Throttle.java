package com.ebenyra.identity.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * The delays on password attempts. The strong one is on the pair of name and source, so that wrong attempts of others
 * cannot keep a person out; for the name alone there is only a small, capped slowdown, never a refusal.
 */
public final class Throttle {

    public static final Duration WINDOW = Duration.ofMinutes(15);
    public static final int PAIR_FREE = 5;
    public static final int NAME_FREE = 20;
    public static final Duration NAME_CAP = Duration.ofSeconds(2);
    /** A known browser has a hard limit of its own in this window, after which it is forgotten. */
    public static final int DEVICE_LIMIT = 10;
    /** While a realm is over its limit: what a source, and its larger network, may have failed and still be heard. */
    public static final int PRESSURE_SOURCE_FREE = 3;

    public static final int PRESSURE_AGGREGATE_FREE = 30;
    public static final Duration PRESSURE_DELAY = Duration.ofMillis(500);
    /** Failed passwords of one live session in the window. */
    public static final int SESSION_PASSWORD_LIMIT = 5;

    /** Failed codes of a subject, over all sources, in 24 hours. */
    public static final int FACTOR_LIMIT = 10;
    /** Failed codes of one live session in 24 hours. */
    public static final int SESSION_FACTOR_LIMIT = 5;
    /** Mail requests of one kind for a name and from a source in the window. */
    public static final int MAILS_PER_NAME = 3;

    public static final int MAILS_PER_SOURCE = 30;
    public static final int STARTS_PER_SOURCE = 60;
    /** Locks, and disablings, of one caller in an hour. */
    public static final int CONTAINMENTS_PER_HOUR = 3;

    private Throttle() {}

    /** Whether this pair must still wait. Pending reservations count as failures. */
    public static boolean refused(int pairFailures, Instant lastPairFailure, Instant now) {
        if (pairFailures < PAIR_FREE || lastPairFailure == null) {
            return false;
        }
        long seconds = Math.min(300, 1L << Math.min(20, pairFailures - PAIR_FREE));
        return now.isBefore(lastPairFailure.plusSeconds(seconds));
    }

    public static Duration slowdown(int nameFailures) {
        if (nameFailures < NAME_FREE) {
            return Duration.ZERO;
        }
        Duration delay = Duration.ofMillis(100L * (nameFailures - NAME_FREE + 1L));
        return delay.compareTo(NAME_CAP) > 0 ? NAME_CAP : delay;
    }
}
