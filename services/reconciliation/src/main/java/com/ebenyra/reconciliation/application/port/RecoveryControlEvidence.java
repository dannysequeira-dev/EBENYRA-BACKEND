package com.ebenyra.reconciliation.application.port;

/** Hands the evidence of a recovery run to the recovery control plane. */
public interface RecoveryControlEvidence {

    /** What the control plane answered. Nothing here is an approval. */
    record Receipt(boolean kept, String detail) {}

    /**
     * @param statement the canonical statement of the run
     * @return whether the control plane kept it; a refusal or an outage is a receipt, not an exception
     */
    Receipt submit(java.util.UUID incidentId, byte[] statement);

    /**
     * What the control plane answered to a request for a ticket.
     *
     * @param sequence the ticket, which is at least 1 when it was issued and 0 when it was not
     * @param detail a code that says why a ticket was not issued
     */
    record Ticket(boolean issued, long sequence, String detail) {}

    /**
     * Asks for the ticket of a run of this scope. It is asked before the run reads anything, so that a run that
     * began later holds a higher ticket. A refusal or an outage is a ticket that was not issued, not an exception.
     */
    Ticket ticket(java.util.UUID incidentId, com.ebenyra.common.domain.valueobjects.Scope scope);
}
