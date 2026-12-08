package com.ebenyra.recoverycontrol.application.port;

import java.util.OptionalLong;
import java.util.UUID;

/**
 * The tickets that order the runs of one scope of one incident. A ticket is issued before its run reads anything, and
 * only the run that holds the highest ticket of its scope can be kept.
 */
public interface RunTickets {

    /** The sequence that the next ticket of the scope takes: one above the highest, or 1. */
    long next(UUID incident, String scope);

    void issue(UUID incident, String scope, long runSequence, long logSequence);

    OptionalLong highest(UUID incident, String scope);
}
