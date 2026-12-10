package com.ebenyra.recoverycontrol.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * The bounds on the run tickets of one scope of one incident. A ticket is issued before a run reads anything, and the
 * incident is not eligible while the newest ticket of a scope has no kept run. Without a bound, a credential that may
 * issue tickets (only Reconciliation's) could issue them without end, or a run that crashes again and again could leave
 * any number of them behind.
 *
 * <p>An <em>outstanding</em> ticket is one above the newest kept run of its scope. It is superseded by the next ticket
 * and never counts as resolved: only a run kept under the newest ticket ends the wait. The database counts the same
 * limits again in a trigger (migration V12) against {@code recovery_limits}.
 *
 * @param maxOutstandingPerScope the tickets above the newest kept run of one scope
 * @param maxPerScope the tickets that one scope of one incident ever takes
 */
public record TicketLimits(long maxOutstandingPerScope, long maxPerScope) {

    public static final long DEFAULT_OUTSTANDING_PER_SCOPE = 5;
    public static final long DEFAULT_PER_SCOPE = 100;

    /** Hard ceilings, the same as the CHECK constraints of {@code recovery_limits}. */
    public static final long CEILING_OUTSTANDING_PER_SCOPE = 20;

    public static final long CEILING_PER_SCOPE = 500;

    /** At most one control log entry for a refused ticket of one scope of one incident in this time. */
    public static final Duration REFUSAL_LOG_INTERVAL = Duration.ofMinutes(15);

    public TicketLimits {
        if (maxOutstandingPerScope < 1 || maxPerScope < 1) {
            throw new IllegalArgumentException("A ticket limit is positive");
        }
        if (maxOutstandingPerScope > CEILING_OUTSTANDING_PER_SCOPE || maxPerScope > CEILING_PER_SCOPE) {
            throw new IllegalArgumentException("A ticket limit is at most " + CEILING_OUTSTANDING_PER_SCOPE
                    + " outstanding and " + CEILING_PER_SCOPE + " in all per scope");
        }
        if (maxOutstandingPerScope > maxPerScope) {
            throw new IllegalArgumentException("The outstanding tickets of a scope are within all of its tickets");
        }
    }

    public static TicketLimits defaults() {
        return new TicketLimits(DEFAULT_OUTSTANDING_PER_SCOPE, DEFAULT_PER_SCOPE);
    }

    /** Whether a refusal is to be written to the control log: the first one, then one per interval. */
    public static boolean refusalLogDue(Instant lastLogged, Instant now) {
        return lastLogged == null || !now.isBefore(lastLogged.plus(REFUSAL_LOG_INTERVAL));
    }
}
