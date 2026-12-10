package com.ebenyra.recoverycontrol.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * What a service that reports a watermark below its floor means, and what the control plane can and
 * cannot know about it. There are three cases and only the second is decided here:
 *
 * <ol>
 *   <li><b>An earlier epoch.</b> A gate that is still in an older epoch is already refused by its own
 *       admission and by the coordinator, and its watermark raises no floor. This is not a regression.
 *   <li><b>The same epoch, reported below the floor.</b> The counter of the service went back inside the
 *       epoch, as after an undeclared restore of its database. This is detected, and the service is
 *       refused a lease until another epoch starts.
 *   <li><b>The same epoch, restored within the last lease interval before the dump.</b> The restored
 *       counter is not below anything that the control plane has seen, so nothing is detected. The window
 *       is the interval between two requests of the service, and it is a limit of this check. Detecting
 *       it, and a restore of the control database itself, needs the trust anchor of ADR-023, which is
 *       not built.
 * </ol>
 */
public final class WatermarkRegression {

    /**
     * At most one control log entry for one service and epoch in this time, whatever it reports: a
     * restored counter keeps moving, so no two reports are the same.
     */
    public static final Duration LOG_INTERVAL = Duration.ofMinutes(15);

    private WatermarkRegression() {}

    /**
     * Case 2: the report counts for the floor of the epoch (it is above 0) and is below the floor that
     * was signed before it.
     *
     * @param counted the watermark if it counts for the floor of the epoch, otherwise 0
     * @param floorBefore the floor of that service and epoch before this report
     */
    public static boolean below(long counted, long floorBefore) {
        return counted > 0 && counted < floorBefore;
    }

    /** Whether this report is to be written to the control log: the first one, then one per interval. */
    public static boolean logDue(Instant lastLogged, Instant now) {
        return lastLogged == null || !now.isBefore(lastLogged.plus(LOG_INTERVAL));
    }
}
