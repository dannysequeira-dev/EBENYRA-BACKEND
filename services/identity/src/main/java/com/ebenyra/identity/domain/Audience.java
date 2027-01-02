package com.ebenyra.identity.domain;

import java.time.Duration;

/** Who a realm is for, with the ceilings that policy can only shorten. */
public enum Audience {
    PLAYER(15, Duration.ofMinutes(30), Duration.ofHours(12)),
    STAFF(12, Duration.ofMinutes(15), Duration.ofHours(8));

    private final int minimumPassword;
    private final Duration idle;
    private final Duration absolute;

    Audience(int minimumPassword, Duration idle, Duration absolute) {
        this.minimumPassword = minimumPassword;
        this.idle = idle;
        this.absolute = absolute;
    }

    public int minimumPassword() {
        return minimumPassword;
    }

    public Duration idle() {
        return idle;
    }

    /** How long an authentication counts as recent for a sensitive action. */
    public Duration recent() {
        return this == STAFF ? Duration.ofMinutes(5) : Duration.ofMinutes(10);
    }

    public Duration absolute() {
        return absolute;
    }
}
