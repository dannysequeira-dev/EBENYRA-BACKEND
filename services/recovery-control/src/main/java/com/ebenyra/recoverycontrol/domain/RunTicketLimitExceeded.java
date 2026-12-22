package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;

/**
 * A ticket request that would exceed a bound on the tickets of one scope. It is a 409 with the code
 * {@code RUN_TICKET_LIMIT}. No ticket is issued and the incident stays as it was: it never becomes eligible by
 * a refusal, and a refusal never unfreezes it either. The refusal is entered in the control log, at most once in
 * {@link TicketLimits#REFUSAL_LOG_INTERVAL} for a scope of an incident.
 */
public final class RunTicketLimitExceeded extends Problem {

    /** Which bound was reached. */
    public enum Limit {
        OUTSTANDING_TICKETS,
        TICKETS_PER_SCOPE
    }

    private final Limit limit;
    private final long highestTicket;

    public RunTicketLimitExceeded(Limit limit, long highestTicket, String message) {
        super(ErrorKind.CONFLICT, "RUN_TICKET_LIMIT", message, false);
        this.limit = limit;
        this.highestTicket = highestTicket;
    }

    public Limit limit() {
        return limit;
    }

    /** The highest ticket of the scope when the request was refused, or -1 when the database refused it. */
    public long highestTicket() {
        return highestTicket;
    }
}
