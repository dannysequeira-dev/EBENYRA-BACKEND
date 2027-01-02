package com.ebenyra.infrastructure.delegatedcontext;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * The time of S02 as a verifier knows it (F012-07): anchored at the midpoint of the send and receive times of the
 * answer on the own monotonic clock, and advanced by that clock. A step of the wall clock changes nothing. An answer
 * with a round trip above 4 s, or no good measurement for 10 minutes, leaves no time at all.
 */
public final class RemoteClock {

    private static final long MAX_ROUND_TRIP = Duration.ofSeconds(4).toNanos();
    private static final long MAX_AGE = Duration.ofMinutes(10).toNanos();

    private record Anchor(Instant remote, long at) {}

    private final LongSupplier monotonic;
    private volatile Anchor anchor;

    public RemoteClock(LongSupplier monotonic) {
        this.monotonic = monotonic;
    }

    /** @return whether the measurement is good; a bad one also ends the earlier anchor */
    public boolean measured(long sentNanos, long receivedNanos, Instant remote) {
        long roundTrip = receivedNanos - sentNanos;
        boolean good = roundTrip >= 0 && roundTrip <= MAX_ROUND_TRIP;
        anchor = good ? new Anchor(remote, sentNanos + roundTrip / 2) : null;
        return good;
    }

    public Optional<Instant> now() {
        Anchor current = anchor;
        if (current == null) {
            return Optional.empty();
        }
        long elapsed = monotonic.getAsLong() - current.at();
        return elapsed > MAX_AGE
                ? Optional.empty()
                : Optional.of(current.remote().plusNanos(elapsed));
    }

    /** How far a wall clock is ahead of S02: measured for operators, never used to judge a context. */
    public Optional<Duration> difference(Instant wallClock) {
        return now().map(remote -> Duration.between(remote, wallClock));
    }
}
