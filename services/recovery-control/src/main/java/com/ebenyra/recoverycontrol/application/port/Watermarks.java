package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.Participant;
import java.time.Instant;
import java.util.Optional;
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

    /**
     * A regression kept for a service in one epoch. It is never cleared within the epoch, and another epoch
     * has none.
     *
     * @param firstReported the first watermark that was below the floor
     * @param latestReported the watermark of the latest refused request
     * @param count the requests refused for it
     * @param loggedAt when it was last written to the control log, or null
     */
    record Regression(long firstReported, long latestReported, long count, Instant loggedAt) {}

    Optional<Regression> regression(Participant service, long epoch);

    /**
     * Keeps one more refused request. The first call starts the regression; later calls only count and
     * move the latest report.
     *
     * @param logged whether this request was written to the control log
     */
    void keepRegression(Participant service, long epoch, long reported, Instant now, boolean logged);
}
