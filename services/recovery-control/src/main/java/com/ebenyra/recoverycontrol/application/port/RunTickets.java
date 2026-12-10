package com.ebenyra.recoverycontrol.application.port;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * The tickets that order the runs of one scope of one incident. A ticket is issued before its run reads anything, and
 * only the run that holds the highest ticket of its scope can be kept.
 */
public interface RunTickets {

    /** The sequence that the next ticket of the scope takes: one above the highest, or 1. */
    long next(UUID incident, String scope);

    /**
     * Issues the ticket. The database refuses one that is not exactly one above the highest, and one beyond the bounds
     * of {@code recovery_limits}: that is a {@code RunTicketLimitExceeded}.
     */
    void issue(UUID incident, String scope, long runSequence, long logSequence);

    OptionalLong highest(UUID incident, String scope);

    /**
     * Where the tickets of a scope stand.
     *
     * @param highest the highest ticket issued, or 0
     * @param newestKept the sequence of the newest kept run of the scope, or 0
     */
    record Standing(long highest, long newestKept) {

        /** The tickets above the newest kept run: begun, and not kept. */
        public long outstanding() {
            return highest - newestKept;
        }
    }

    Standing standing(UUID incident, String scope);

    /** When a refused ticket of the scope was last entered in the control log. */
    Optional<Instant> lastRefusalLogged(UUID incident, String scope);

    void recordRefusal(UUID incident, String scope, long logSequence, String limit, long highest, Instant at);
}
