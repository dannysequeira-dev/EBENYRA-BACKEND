package com.ebenyra.tradingoperations.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One revision of a trader's lock on a market of a profile. While it holds, nothing that follows a source may price
 * the market. It never affects what the publication owner refuses or takes down.
 */
public record Lock(
        UUID profileId,
        UUID eventId,
        UUID marketId,
        long revision,
        boolean locked,
        Instant lockedUntil,
        String actor,
        String reason,
        Instant recordedAt) {

    public boolean holds(Instant now) {
        return locked && lockedUntil.isAfter(now);
    }

    /** Since when the market is free again; only meaningful when the lock does not hold. */
    public Instant freedAt() {
        return locked ? lockedUntil : recordedAt;
    }
}
