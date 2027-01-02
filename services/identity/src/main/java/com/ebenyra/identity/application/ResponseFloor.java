package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.PasswordHasher;
import java.time.Duration;

/**
 * The shortest answer of the calls that hash. A value below a verification measured here hides nothing, so the service
 * does not start with it.
 */
public final class ResponseFloor {

    private final Duration minimum;

    public ResponseFloor(PasswordHasher hasher, Duration minimum) {
        Duration needed = hasher.slowest();
        if (minimum.compareTo(needed) < 0) {
            throw new IllegalStateException("ebenyra.identity.minimum-response is below the " + needed.toMillis()
                    + " ms that a verification takes here with these parameters");
        }
        this.minimum = minimum;
    }

    public Duration minimum() {
        return minimum;
    }
}
