package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.Participant;
import java.time.Instant;
import java.util.Set;

/**
 * The highest watermark that counted for each service in each epoch, and when it last asked for a
 * lease. A new epoch starts a floor of its own, because a declared restore moves a counter back.
 */
public interface Watermarks {

    /**
     * Records the request. The floor of that service and epoch never decreases.
     *
     * @param counted the watermark if it counts for the floor of the epoch, otherwise 0
     */
    void observe(Participant service, long epoch, long counted, Instant now);

    /** The floor of a service in one epoch, or 0. */
    long floor(Participant service, long epoch);

    Set<Participant> seenSince(Instant since);
}
