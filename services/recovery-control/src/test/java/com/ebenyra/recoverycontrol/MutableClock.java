package com.ebenyra.recoverycontrol;

import com.ebenyra.recoverycontrol.application.port.ControlClock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;

/** The real clock, moved forward when a test must not wait for a deadline or an expiry. */
final class MutableClock implements ControlClock {

    private final AtomicReference<Duration> ahead = new AtomicReference<>(Duration.ZERO);

    @Override
    public Instant now() {
        return Instant.now().plus(ahead.get()).truncatedTo(ChronoUnit.MICROS);
    }

    void advance(Duration by) {
        ahead.updateAndGet(current -> current.plus(by));
    }
}
