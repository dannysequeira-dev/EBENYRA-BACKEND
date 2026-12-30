package com.ebenyra.tenancypolicy.application.port;

import java.time.Instant;
import java.util.UUID;

/** What the open transaction states to the database and reads from it. */
public interface TransactionContext {

    /** The security epoch that is stored (-1 when there is none) and the epoch of the directory head. */
    record Epochs(long security, long directory) {}

    /** Names the tenant whose rows this transaction may see and write. */
    void tenant(UUID tenantId);

    /** Lets this transaction see and write every tenant: platform changes and platform-wide reads only. */
    void platform();

    /**
     * Gives this transaction, and no other, a longer bound than a request has: it appends the whole state of a new
     * epoch at once, and a service that could not finish it would never open again.
     */
    void allowWholeStateRewrite();

    /** The clock of the database, which orders intervals and publications. */
    Instant now();

    Epochs epochs();

    /**
     * The same, holding the stored epoch until the transaction ends, so that it cannot be raised under a command
     * that has read it.
     */
    Epochs lockEpochs();

    /** Lets this transaction wait longer for a lock: a protective command does not give up behind a publication. */
    void waitForProtection();
}
